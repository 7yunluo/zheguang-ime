#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
"""Export & Static-QDQ quantize ZheGuang desktop models for NPU execution.

Why this tool exists:
  Existing ZheGuang CPU models (`macbert4csc-int8.onnx`, `qideberta-csc-int8.onnx`,
  `xasr-streaming/encoder.int8.onnx`, `sensevoice/model.int8.onnx`, `qwen3-asr/encoder.int8.onnx`)
  use Dynamic INT8 (`DynamicQuantizeLinear` + `MatMulInteger`) and dynamic input shapes.
  Desktop NPUs (AMD XDNA 2 VitisAI EP, Intel OpenVINO NPU, Qualcomm QNN HTP) require
  static input shapes + Static-QDQ (`QuantizeLinear` / `DequantizeLinear`) or static FP16/BF16.

Verified AMD XDNA 2 NPU recipes baked in:
  1. `macbert4csc` / `qideberta-csc` (Sentence Guess CSC):
     - Static `[1, 64]` (configurable `--seq-len 32|64|128`), finite `-50.0` additive mask
       (eliminates transformers>=5.x `-3.4e38` / `aten::index` chains), native opset-20 `Gelu`,
       Static-QDQ A16W8 (`QUInt16` activations + `QInt8` per-channel symmetric weights) with a
       real Chinese IME calibration corpus.
     - Fuses all 12 BERT layers + 21,128-vocab LM head into 1 unified VitisAI `EPContext` subgraph
       (~9.99 ms on AMD XDNA 2 NPU vs ~43.96 ms CPU 2T / ~41.32 ms CPU 4T).
  2. `qwen3-conv` (Qwen3-ASR 0.6B `conv_frontend.onnx` FP32 -> Static-QDQ INT8):
     - Freezes `['batch', 'n_frames', 128]` -> static `[1, 100, 128]` (`batch=1` across all 3
       Conv2D layers — critical workaround for AMD VitisAI Conv2D batch>1 accuracy bug!),
       folds dynamic shape ops, and applies Static-QDQ U8S8 per-channel quantization across
       all ops (fusing all 3 Conv2D + GELU blocks into 1 unified NPU `EPContext` subgraph:
       ~1.53 ms on AMD XDNA 2 NPU vs ~17.12 ms FP32 CPU 4T, cosine_sim=0.99972).
  3. `sensevoice` (SenseVoice FP32 `model.onnx` -> Static-QDQ):
     - Freezes `['N', 'T', 560]` -> static `[1, T, 560]` (`x_length == T`), preserves all
       `sherpa-onnx` metadata properties (`neg_mean`, `inv_stddev`, `lfr_*`, `lang_*`, etc.),
       and applies Static-QDQ A16W8/U8S8 per-channel quantization (`cosine_sim=0.99993` on CPU;
       note 70-layer SANM graph with 140 `Where` masks currently exceeds VitisAI 300s compile
       budget on XDNA 2 — see `--help` / docs).
  4. `convert-onnx`:
     - Generic FP32 ONNX static-shape freezer + Static-QDQ converter for custom speech encoders.
  5. `verify`:
     - Runs `zheguang-cli npu-compile` + `npu-bench` (with CWD locked to cache dir so VitisAI
       never pollutes the repository with `original-*-signature.txt`).

All generated models should be written outside the git repository (e.g. a dist/ or scratch/ dir).

Examples:
  python tools/export_npu_models.py macbert4csc --out ./npu_dist --seq-len 64
  python tools/export_npu_models.py qideberta-csc --out ./npu_dist --seq-len 64
  python tools/export_npu_models.py qwen3-conv --input %APPDATA%/ZheGuang/models/speech/qwen3-asr-0.6B-int8/conv_frontend.onnx --out ./npu_dist
  python tools/export_npu_models.py sensevoice --input ./model.onnx --out ./npu_dist --frames 100
  python tools/export_npu_models.py verify --cli ./windows/build-x64/Release/zheguang-cli.exe --model ./npu_dist/macbert4csc-npu-qdq.onnx --cache-dir ./npu_dist/cache
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import wave
from collections import Counter
from pathlib import Path

# Reuse CSC export & validation helpers from build_guess_model.py
SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import build_guess_model as bgm  # noqa: E402


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _safe_print_json(data: dict) -> None:
    """Print indented JSON safely even on non-UTF-8 Windows console codepages."""
    text = json.dumps(data, indent=2, ensure_ascii=False)
    try:
        bgm.safe_print(text)
    except UnicodeEncodeError:
        print(json.dumps(data, indent=2, ensure_ascii=True))


def _validate_static_input_shapes(model) -> None:
    """Raise ValueError if any non-initializer graph input still has dynamic/non-positive dims."""
    init_names = {init.name for init in model.graph.initializer}
    dynamic_inputs = []
    for inp in model.graph.input:
        if inp.name in init_names:
            continue
        dims = [
            d.dim_value if d.dim_value > 0 else (d.dim_param or -1)
            for d in inp.type.tensor_type.shape.dim
        ]
        if any(isinstance(d, str) or d <= 0 for d in dims):
            dynamic_inputs.append((inp.name, dims))
    if dynamic_inputs:
        raise ValueError(
            f"Model still has dynamic input shapes: {dynamic_inputs}. "
            "Pass --fix-dim NAME=VALUE for every symbolic/dynamic dimension."
        )


def _collect_excluded_nodes_safe(prep_path: Path, excl_ops: set[str]) -> list[str]:
    """Assign deterministic names to unnamed nodes before excluding ops, never returning ''."""
    import onnx

    mp = onnx.load(str(prep_path), load_external_data=False)
    n_renamed = bgm.ensure_unique_node_names(mp)
    if n_renamed > 0:
        onnx.save(mp, str(prep_path))
    return sorted({n.name for n in mp.graph.node if n.op_type in excl_ops and n.name})


def inspect_exported_onnx(path: Path) -> dict:
    import onnx

    m = onnx.load(str(path), load_external_data=False)
    init_names = {init.name for init in m.graph.initializer}
    inputs = [
        {
            "name": i.name,
            "elem_type": i.type.tensor_type.elem_type,
            "dims": [d.dim_value if d.dim_value > 0 else (d.dim_param or -1) for d in i.type.tensor_type.shape.dim],
        }
        for i in m.graph.input
        if i.name not in init_names
    ]
    outputs = [
        {
            "name": o.name,
            "elem_type": o.type.tensor_type.elem_type,
            "dims": [d.dim_value if d.dim_value > 0 else (d.dim_param or -1) for d in o.type.tensor_type.shape.dim],
        }
        for o in m.graph.output
    ]
    ops = Counter(n.op_type for n in m.graph.node)
    has_dynamic = any(
        isinstance(d, str) or d <= 0 for inp in inputs for d in inp["dims"]
    )
    dyn_quant = ops.get("DynamicQuantizeLinear", 0) + ops.get("MatMulInteger", 0) + ops.get("DynamicQuantizeMatMul", 0)
    qdq = ops.get("QuantizeLinear", 0) + ops.get("DequantizeLinear", 0)
    return {
        "path": str(path),
        "size_mb": round(path.stat().st_size / (1024 * 1024), 2),
        "ir_version": m.ir_version,
        "opsets": [(o.domain, o.version) for o in m.opset_import],
        "total_nodes": len(m.graph.node),
        "qdq_nodes": qdq,
        "dynamic_quant_nodes": dyn_quant,
        "has_dynamic_input_shapes": has_dynamic,
        "inputs": inputs,
        "outputs": outputs,
        "top_ops": dict(ops.most_common(12)),
    }


def parse_quant_preset(preset: str):
    from onnxruntime.quantization import QuantType

    p = preset.lower()
    if p == "u16s8":
        return QuantType.QUInt16, QuantType.QInt8, False
    if p == "u8s8":
        return QuantType.QUInt8, QuantType.QInt8, False
    if p == "s8s8":
        return QuantType.QInt8, QuantType.QInt8, True
    raise ValueError(f"Unsupported quant preset '{preset}' (expected u16s8|u8s8|s8s8)")


def copy_metadata_props(src_meta: dict[str, str], onnx_path: Path) -> None:
    import onnx

    if not src_meta:
        return
    m = onnx.load(str(onnx_path))
    existing = {p.key for p in m.metadata_props}
    changed = False
    for k, v in src_meta.items():
        if k not in existing:
            p = m.metadata_props.add()
            p.key = k
            p.value = v
            changed = True
    if changed:
        onnx.save(m, str(onnx_path))


def _default_qwen3_conv_path() -> Path:
    appdata = os.environ.get("APPDATA", "")
    if appdata:
        cand = Path(appdata) / "ZheGuang" / "models" / "speech" / "qwen3-asr-0.6B-int8" / "conv_frontend.onnx"
        if cand.is_file():
            return cand
    return Path("conv_frontend.onnx")


def cmd_csc(args: argparse.Namespace, default_model_id: str) -> None:
    bgm.export_and_quantize(
        model_id=args.model or default_model_id,
        out_dir=args.out,
        opset=args.opset,
        skip_smoke=args.skip_smoke,
        out_model_name=args.out_model_name,
        out_vocab_name=args.out_vocab_name,
        trust_remote_code=args.trust_remote_code,
        npu_qdq=True,
        seq_len=args.seq_len,
        quant_preset=args.quant_preset,
        calib_file=args.calib_file,
        mask_fill=args.mask_fill,
    )


def cmd_qwen3_conv(args: argparse.Namespace) -> None:
    import numpy as np
    import onnx
    from onnx import shape_inference
    import onnxruntime as ort
    from onnxruntime.quantization import (
        CalibrationDataReader,
        CalibrationMethod,
        QuantFormat,
        quantize_static,
    )
    from onnxruntime.quantization.shape_inference import quant_pre_process
    from onnxruntime.tools.onnx_model_utils import fix_output_shapes, make_dim_param_fixed

    src = Path(args.input)
    if not src.is_file():
        raise FileNotFoundError(f"Input conv_frontend.onnx not found: {src}")
    if args.frames <= 0:
        raise ValueError(f"--frames must be > 0, got {args.frames}")
    if args.calib_samples <= 0:
        raise ValueError(f"--calib-samples must be > 0, got {args.calib_samples}")

    if args.frames != 100:
        bgm.safe_print(
            f"[WARN] --frames={args.frames}: Qwen3-ASR conv_frontend reshapes frames into 100-frame "
            f"Conv2D batches. Values >100 produce batch>1 inside Conv2D, which can lose accuracy on "
            f"AMD VitisAI EP; --frames 100 (batch=1) is strongly recommended.",
            file=sys.stderr,
        )

    args.out.mkdir(parents=True, exist_ok=True)
    out_onnx = args.out / (args.out_model_name or "conv_frontend.npu.qdq.onnx")

    bgm.safe_print(f"[1/3] Freezing {src} to static [1, {args.frames}, 128] and folding shape ops...")
    m = onnx.load(str(src))
    meta = {p.key: p.value for p in m.metadata_props}
    make_dim_param_fixed(m.graph, "batch", 1)
    make_dim_param_fixed(m.graph, "n_frames", args.frames)
    m = shape_inference.infer_shapes(m)
    fix_output_shapes(m)
    _validate_static_input_shapes(m)

    with tempfile.TemporaryDirectory(prefix="zg_qwen3_conv_") as tmp_str:
        tmp = Path(tmp_str)
        raw_static = tmp / "conv_raw_static.onnx"
        folded = tmp / "conv_folded.onnx"
        prep = tmp / "conv_prep.onnx"
        onnx.save(m, str(raw_static))

        so = ort.SessionOptions()
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        so.optimized_model_filepath = str(folded)
        _ = ort.InferenceSession(str(raw_static), sess_options=so, providers=["CPUExecutionProvider"])

        quant_pre_process(str(folded), str(prep), skip_symbolic_shape=False, skip_optimization=False)

        act_type, wt_type, act_sym = parse_quant_preset(args.quant_preset)
        per_channel = not args.per_tensor

        class _MelCalibReader(CalibrationDataReader):
            def __init__(self, n_frames: int, n_samples: int):
                rng = np.random.default_rng(2026)
                samples = []
                for i in range(n_samples):
                    base = rng.standard_normal((1, n_frames, 128)).astype(np.float32) * 0.65
                    env = np.clip(
                        np.sin(np.linspace(0, (i % 5 + 1) * np.pi, n_frames)), 0.05, 1.0
                    ).astype(np.float32)
                    freq_tilt = np.linspace(0.6, -0.8, 128, dtype=np.float32)
                    x = (base * env[None, :, None] + freq_tilt[None, None, :]).astype(np.float32)
                    samples.append({"input_features": x})
                self._iter = iter(samples)

            def get_next(self):
                return next(self._iter, None)

        bgm.safe_print(
            f"[2/3] Running Static-QDQ quantization ({args.quant_preset}, per_channel={per_channel}, "
            f"calib_N={args.calib_samples}) -> {out_onnx}"
        )
        with bgm.atomic_file_output(out_onnx) as tmp_out:
            quantize_static(
                model_input=str(prep),
                model_output=str(tmp_out),
                calibration_data_reader=_MelCalibReader(args.frames, args.calib_samples),
                quant_format=QuantFormat.QDQ,
                activation_type=act_type,
                weight_type=wt_type,
                per_channel=per_channel,
                reduce_range=False,
                calibrate_method=CalibrationMethod.MinMax,
                extra_options={
                    "ActivationSymmetric": act_sym,
                    "WeightSymmetric": True,
                    "QDQKeepRemovableActivations": True,
                },
            )
            copy_metadata_props(meta, tmp_out)
            info = inspect_exported_onnx(tmp_out)
            if info["has_dynamic_input_shapes"] or info["dynamic_quant_nodes"] > 0 or info["qdq_nodes"] == 0:
                raise RuntimeError(f"Exported model failed Static-QDQ verification: {info}")

    info = inspect_exported_onnx(out_onnx)
    if not args.skip_smoke:
        bgm.safe_print("[3/3] Running FP32 vs Static-QDQ CPU accuracy check...")
        rng = np.random.default_rng(777)
        test_x = (
            rng.standard_normal((1, args.frames, 128)) * 0.65 + np.linspace(0.6, -0.8, 128)
        ).astype(np.float32)
        s_ref = ort.InferenceSession(str(src), providers=["CPUExecutionProvider"])
        s_qdq = ort.InferenceSession(str(out_onnx), providers=["CPUExecutionProvider"])
        y_ref = s_ref.run(None, {"input_features": test_x})[0].astype(np.float64).ravel()
        y_qdq = s_qdq.run(None, {"input_features": test_x})[0].astype(np.float64).ravel()
        cos = float(np.dot(y_ref, y_qdq) / (np.linalg.norm(y_ref) * np.linalg.norm(y_qdq)))
        max_diff = float(np.abs(y_ref - y_qdq).max())
        bgm.safe_print(f"  Output shape={s_qdq.get_outputs()[0].shape}, cosine_sim={cos:.6f}, max_abs_diff={max_diff:.4f}")

    bgm.safe_print("\nArtifact ready:")
    bgm.safe_print(f"  {out_onnx}  ({info['size_mb']:.2f} MB, sha256={sha256_file(out_onnx)})")
    bgm.safe_print(f"  Summary: nodes={info['total_nodes']}, qdq={info['qdq_nodes']}, inputs={info['inputs']}, outputs={info['outputs']}")


def _compute_sensevoice_lfr_from_wav(wav_path: Path, meta: dict[str, str]):
    import numpy as np

    if not wav_path.is_file():
        raise FileNotFoundError(f"Calibration WAV file not found: {wav_path}")

    with wave.open(str(wav_path), "rb") as wf:
        sr = wf.getframerate()
        nch = wf.getnchannels()
        sw = wf.getsampwidth()
        raw = wf.readframes(wf.getnframes())
    if sr != 16000:
        raise ValueError(f"SenseVoice calibration WAV must be 16000 Hz, got {sr} Hz ({wav_path})")
    if sw != 2:
        raise ValueError(f"Expected 16-bit PCM wav, got {sw * 8}-bit")
    pcm = np.frombuffer(raw, dtype=np.int16).astype(np.float32)
    if nch > 1:
        pcm = pcm.reshape(-1, nch)[:, 0]
    if len(pcm) == 0:
        raise ValueError(f"Calibration WAV contains no audio samples: {wav_path}")

    frame_len = int(round(sr * 0.025))
    frame_shift = int(round(sr * 0.010))
    if len(pcm) < frame_len:
        pcm = np.pad(pcm, (0, frame_len - len(pcm)), mode="constant")
    n_fft = 512
    num_bins = 80
    n_frames = 1 + (len(pcm) - frame_len) // frame_shift
    frames = np.zeros((n_frames, frame_len), dtype=np.float32)
    for i in range(n_frames):
        s = i * frame_shift
        f = pcm[s : s + frame_len].copy()
        f -= np.mean(f)
        f[1:] = f[1:] - 0.97 * f[:-1]
        f[0] = f[0] - 0.97 * f[0]
        frames[i] = f
    frames *= np.hamming(frame_len).astype(np.float32)[None, :]
    spec = np.fft.rfft(frames, n=n_fft, axis=-1)
    power = (spec.real ** 2 + spec.imag ** 2).astype(np.float32)

    def hz_to_mel(hz):
        return 1127.0 * np.log(1.0 + hz / 700.0)

    mel_pts = np.linspace(hz_to_mel(20.0), hz_to_mel(sr / 2.0), num_bins + 2)
    fft_mels = hz_to_mel(np.linspace(0.0, sr / 2.0, n_fft // 2 + 1))
    fb = np.zeros((num_bins, n_fft // 2 + 1), dtype=np.float32)
    for m_idx in range(num_bins):
        left, center, right = mel_pts[m_idx], mel_pts[m_idx + 1], mel_pts[m_idx + 2]
        fb[m_idx] = np.maximum(0.0, np.minimum((fft_mels - left) / (center - left), (right - fft_mels) / (right - center)))
    fbank = np.log(np.maximum(power @ fb.T, np.finfo(np.float32).eps)).astype(np.float32)

    w = int(meta.get("lfr_window_size", "7"))
    shift = int(meta.get("lfr_window_shift", "6"))
    t_lfr = int(np.ceil(fbank.shape[0] / shift))
    fbank = np.vstack([np.repeat(fbank[:1], (w - 1) // 2, axis=0), fbank])
    lfr_list = []
    for i in range(t_lfr):
        chunk = fbank[i * shift : i * shift + w]
        if chunk.shape[0] < w:
            chunk = np.vstack([chunk, np.repeat(fbank[-1:], w - chunk.shape[0], axis=0)])
        lfr_list.append(chunk.reshape(-1))
    out = np.stack(lfr_list, axis=0).astype(np.float32)
    if "neg_mean" in meta and "inv_stddev" in meta:
        neg_mean = np.array([float(x) for x in meta["neg_mean"].split(",")], dtype=np.float32)
        inv_std = np.array([float(x) for x in meta["inv_stddev"].split(",")], dtype=np.float32)
        out = (out + neg_mean[None, :]) * inv_std[None, :]
    return out


def cmd_sensevoice(args: argparse.Namespace) -> None:
    import numpy as np
    import onnx
    from onnx import shape_inference
    import onnxruntime as ort
    from onnxruntime.quantization import (
        CalibrationDataReader,
        CalibrationMethod,
        QuantFormat,
        quantize_static,
    )
    from onnxruntime.quantization.shape_inference import quant_pre_process
    from onnxruntime.tools.onnx_model_utils import fix_output_shapes, make_dim_param_fixed

    src = Path(args.input)
    if not src.is_file():
        raise FileNotFoundError(
            f"SenseVoice FP32 model.onnx not found: {src}\n"
            "Download FP32 model.onnx from csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17."
        )
    if args.frames <= 0:
        raise ValueError(f"--frames must be > 0, got {args.frames}")
    if args.calib_samples <= 0:
        raise ValueError(f"--calib-samples must be > 0, got {args.calib_samples}")
    if args.calib_wav is not None and not Path(args.calib_wav).is_file():
        raise FileNotFoundError(f"Calibration WAV file not found: {args.calib_wav}")

    args.out.mkdir(parents=True, exist_ok=True)
    out_onnx = args.out / (args.out_model_name or "model.npu.qdq.onnx")
    static_t = args.frames

    bgm.safe_print(f"[1/3] Freezing SenseVoice FP32 ({src.name}) to static [1, {static_t}, 560]...")
    m = onnx.load(str(src))
    meta = {p.key: p.value for p in m.metadata_props}
    make_dim_param_fixed(m.graph, "N", 1)
    make_dim_param_fixed(m.graph, "T", static_t)
    m = shape_inference.infer_shapes(m)
    fix_output_shapes(m)
    _validate_static_input_shapes(m)

    base_feats = None
    if args.calib_wav is not None:
        wav_path = Path(args.calib_wav)
        base_feats = _compute_sensevoice_lfr_from_wav(wav_path, meta)
        bgm.safe_print(f"      Loaded calibration wav {wav_path}: LFR shape={base_feats.shape}")

    with tempfile.TemporaryDirectory(prefix="zg_sensevoice_") as tmp_str:
        tmp = Path(tmp_str)
        raw = tmp / "sv_raw.onnx"
        folded = tmp / "sv_folded.onnx"
        prep = tmp / "sv_prep.onnx"
        onnx.save(m, str(raw))

        so = ort.SessionOptions()
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        so.optimized_model_filepath = str(folded)
        _ = ort.InferenceSession(str(raw), sess_options=so, providers=["CPUExecutionProvider"])

        quant_pre_process(str(folded), str(prep), skip_symbolic_shape=False, skip_optimization=False)
        excl_ops = {"Gather", "Where", "Less", "Range", "Cast", "Shape", "ConstantOfShape", "Expand", "Tile", "ReduceMax", "Neg"}
        excl_nodes = _collect_excluded_nodes_safe(prep, excl_ops)

        act_type, wt_type, act_sym = parse_quant_preset(args.quant_preset)
        per_channel = not args.per_tensor

        class _SvCalibReader(CalibrationDataReader):
            def __init__(self, n_samples: int):
                rng = np.random.default_rng(2026)
                langs = [0, 3, 4, 7, 11, 12]
                samples = []
                for i in range(n_samples):
                    if base_feats is not None:
                        shift = 0 if i == 0 else int(rng.integers(0, max(1, base_feats.shape[0] // 2)))
                        aug = np.roll(base_feats, shift, axis=0)
                        if i > 0:
                            aug = aug * float(rng.uniform(0.8, 1.25)) + rng.standard_normal(aug.shape).astype(np.float32) * 0.15
                        if aug.shape[0] >= static_t:
                            x = aug[:static_t]
                        else:
                            x = np.vstack([aug, np.repeat(aug[-1:], static_t - aug.shape[0], axis=0)])
                    else:
                        x = (rng.standard_normal((static_t, 560)) * 0.9).astype(np.float32)
                    samples.append(
                        {
                            "x": x[None, :, :].astype(np.float32),
                            "x_length": np.array([static_t], dtype=np.int32),
                            "language": np.array([langs[i % len(langs)]], dtype=np.int32),
                            "text_norm": np.array([14 if i % 2 == 0 else 15], dtype=np.int32),
                        }
                    )
                self._iter = iter(samples)

            def get_next(self):
                return next(self._iter, None)

        bgm.safe_print(
            f"[2/3] Running Static-QDQ quantization ({args.quant_preset}, per_channel={per_channel}, "
            f"excluded={len(excl_nodes)}, calib_N={args.calib_samples}) -> {out_onnx}"
        )
        with bgm.atomic_file_output(out_onnx) as tmp_out:
            quantize_static(
                model_input=str(prep),
                model_output=str(tmp_out),
                calibration_data_reader=_SvCalibReader(args.calib_samples),
                quant_format=QuantFormat.QDQ,
                activation_type=act_type,
                weight_type=wt_type,
                per_channel=per_channel,
                reduce_range=False,
                nodes_to_exclude=excl_nodes,
                calibrate_method=CalibrationMethod.MinMax,
                extra_options={
                    "ActivationSymmetric": act_sym,
                    "WeightSymmetric": True,
                    "MatMulConstBOnly": False,
                },
            )
            copy_metadata_props(meta, tmp_out)
            info = inspect_exported_onnx(tmp_out)
            if info["has_dynamic_input_shapes"] or info["dynamic_quant_nodes"] > 0 or info["qdq_nodes"] == 0:
                raise RuntimeError(f"Exported SenseVoice model failed Static-QDQ verification: {info}")

    info = inspect_exported_onnx(out_onnx)
    bgm.safe_print("\nArtifact ready:")
    bgm.safe_print(f"  {out_onnx}  ({info['size_mb']:.2f} MB, sha256={sha256_file(out_onnx)})")
    bgm.safe_print(f"  Summary: nodes={info['total_nodes']}, qdq={info['qdq_nodes']}, inputs={info['inputs']}")


def cmd_convert_onnx(args: argparse.Namespace) -> None:
    import numpy as np
    import onnx
    from onnx import shape_inference
    import onnxruntime as ort
    from onnxruntime.quantization import (
        CalibrationDataReader,
        CalibrationMethod,
        QuantFormat,
        quantize_static,
    )
    from onnxruntime.quantization.shape_inference import quant_pre_process
    from onnxruntime.tools.onnx_model_utils import fix_output_shapes, make_dim_param_fixed

    src = Path(args.input)
    if not src.is_file():
        raise FileNotFoundError(f"Input ONNX not found: {src}")
    if args.calib_samples <= 0:
        raise ValueError(f"--calib-samples must be > 0, got {args.calib_samples}")
    args.out.mkdir(parents=True, exist_ok=True)
    out_onnx = args.out / (args.out_model_name or f"{src.stem}.npu.qdq.onnx")

    m = onnx.load(str(src))
    meta = {p.key: p.value for p in m.metadata_props}
    for spec in args.fix_dim or []:
        if "=" not in spec:
            raise ValueError(f"Invalid --fix-dim '{spec}' (expected NAME=VALUE)")
        k, v = spec.split("=", 1)
        dim_val = int(v.strip())
        if dim_val <= 0:
            raise ValueError(f"Invalid --fix-dim '{spec}': dimension value must be > 0")
        make_dim_param_fixed(m.graph, k.strip(), dim_val)
    m = shape_inference.infer_shapes(m)
    fix_output_shapes(m)
    _validate_static_input_shapes(m)

    with tempfile.TemporaryDirectory(prefix="zg_convert_npu_") as tmp_str:
        tmp = Path(tmp_str)
        raw = tmp / "raw.onnx"
        folded = tmp / "folded.onnx"
        prep = tmp / "prep.onnx"
        onnx.save(m, str(raw))

        so = ort.SessionOptions()
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        so.optimized_model_filepath = str(folded)
        sess = ort.InferenceSession(str(raw), sess_options=so, providers=["CPUExecutionProvider"])

        quant_pre_process(str(folded), str(prep), skip_symbolic_shape=False, skip_optimization=False)
        excl_ops = {"Gather", "Where", "Less", "Range", "Cast", "Shape", "ConstantOfShape"}
        excl_nodes = _collect_excluded_nodes_safe(prep, excl_ops)

        act_type, wt_type, act_sym = parse_quant_preset(args.quant_preset)
        per_channel = not args.per_tensor

        in_specs = [(i.name, i.type, i.shape) for i in sess.get_inputs()]

        class _GenericCalibReader(CalibrationDataReader):
            def __init__(self, n_samples: int):
                rng = np.random.default_rng(2026)
                samples = []
                for _ in range(n_samples):
                    feed = {}
                    for name, ty, sh in in_specs:
                        if any((not isinstance(d, int)) or d <= 0 for d in sh):
                            raise ValueError(
                                f"Input '{name}' has non-static shape {sh}; pass --fix-dim NAME=VALUE."
                            )
                        shape = [int(d) for d in sh]
                        ty_low = ty.strip().lower()
                        inner_ty = ty_low[len("tensor(") : -1] if ty_low.startswith("tensor(") and ty_low.endswith(")") else ty_low
                        if inner_ty == "float16":
                            feed[name] = (rng.standard_normal(shape) * 0.5).astype(np.float16)
                        elif inner_ty in ("double", "float64"):
                            feed[name] = (rng.standard_normal(shape) * 0.5).astype(np.float64)
                        elif inner_ty in ("float", "float32"):
                            feed[name] = (rng.standard_normal(shape) * 0.5).astype(np.float32)
                        elif inner_ty == "int64":
                            feed[name] = np.ones(shape, dtype=np.int64)
                        elif inner_ty == "int32":
                            feed[name] = np.ones(shape, dtype=np.int32)
                        elif inner_ty == "int16":
                            feed[name] = np.ones(shape, dtype=np.int16)
                        elif inner_ty == "int8":
                            feed[name] = np.ones(shape, dtype=np.int8)
                        elif inner_ty == "uint8":
                            feed[name] = np.ones(shape, dtype=np.uint8)
                        elif inner_ty == "uint16":
                            feed[name] = np.ones(shape, dtype=np.uint16)
                        elif inner_ty == "bool":
                            feed[name] = np.ones(shape, dtype=np.bool_)
                        else:
                            raise ValueError(f"Unsupported input tensor type '{ty}' for input '{name}'")
                    samples.append(feed)
                self._iter = iter(samples)

            def get_next(self):
                return next(self._iter, None)

        with bgm.atomic_file_output(out_onnx) as tmp_out:
            quantize_static(
                model_input=str(prep),
                model_output=str(tmp_out),
                calibration_data_reader=_GenericCalibReader(args.calib_samples),
                quant_format=QuantFormat.QDQ,
                activation_type=act_type,
                weight_type=wt_type,
                per_channel=per_channel,
                reduce_range=False,
                nodes_to_exclude=excl_nodes,
                calibrate_method=CalibrationMethod.MinMax,
                extra_options={
                    "ActivationSymmetric": act_sym,
                    "WeightSymmetric": True,
                    "MatMulConstBOnly": False,
                },
            )
            copy_metadata_props(meta, tmp_out)
            info = inspect_exported_onnx(tmp_out)
            if info["has_dynamic_input_shapes"] or info["dynamic_quant_nodes"] > 0 or info["qdq_nodes"] == 0:
                raise RuntimeError(f"Converted model failed Static-QDQ verification: {info}")

    info = inspect_exported_onnx(out_onnx)
    _safe_print_json(info)


def cmd_verify(args: argparse.Namespace) -> None:
    cli = Path(args.cli).resolve()
    model = Path(args.model).resolve()
    cache_dir = Path(args.cache_dir).resolve()
    if not cli.is_file():
        raise FileNotFoundError(f"zheguang-cli executable not found: {cli}")
    if not model.is_file():
        raise FileNotFoundError(f"ONNX model not found: {model}")
    if args.timeout <= 0:
        raise ValueError(f"--timeout must be > 0, got {args.timeout}")
    if args.iters <= 0:
        raise ValueError(f"--iters must be > 0, got {args.iters}")
    if args.warmup < 0:
        raise ValueError(f"--warmup must be >= 0, got {args.warmup}")
    cache_dir.mkdir(parents=True, exist_ok=True)

    bgm.safe_print("[1/3] Inspecting ONNX graph...")
    info = inspect_exported_onnx(model)
    _safe_print_json(info)

    bgm.safe_print(
        f"\n[2/3] Running `zheguang-cli npu-compile` (CWD locked to {cache_dir}, timeout={args.timeout}s)..."
    )
    compile_cmd = [
        str(cli),
        "npu-compile",
        "--model",
        str(model),
        "--ep",
        args.ep,
        "--cache-dir",
        str(cache_dir),
    ]
    if args.skip_bench:
        compile_cmd.append("--skip-bench")
    try:
        p_comp = subprocess.run(compile_cmd, cwd=str(cache_dir), check=False, timeout=args.timeout)
    except subprocess.TimeoutExpired:
        bgm.safe_print(
            f"  [ERROR] npu-compile timed out after {args.timeout}s; aborting before npu-bench.",
            file=sys.stderr,
        )
        sys.exit(1)
    bgm.safe_print(f"  npu-compile exit code: {p_comp.returncode}")
    if p_comp.returncode != 0:
        bgm.safe_print(
            f"  [ERROR] npu-compile failed (rc={p_comp.returncode}); aborting before npu-bench.",
            file=sys.stderr,
        )
        sys.exit(p_comp.returncode or 1)

    bgm.safe_print("\n[3/3] Running `zheguang-cli npu-bench` (CPU vs NPU warm cache)...")
    bench_failed = False
    for ep in ("cpu", args.ep):
        bench_cmd = [
            str(cli),
            "npu-bench",
            "--model",
            str(model),
            "--ep",
            ep,
            "--iters",
            str(args.iters),
            "--warmup",
            str(args.warmup),
            "--cache-dir",
            str(cache_dir),
        ]
        try:
            p_b = subprocess.run(bench_cmd, cwd=str(cache_dir), check=False, timeout=args.timeout)
        except subprocess.TimeoutExpired:
            bgm.safe_print(
                f"  [ERROR] npu-bench (--ep {ep}) timed out after {args.timeout}s.",
                file=sys.stderr,
            )
            sys.exit(1)
        bgm.safe_print(f"  npu-bench (--ep {ep}) exit code: {p_b.returncode}")
        if p_b.returncode != 0:
            bgm.safe_print(
                f"  [ERROR] npu-bench (--ep {ep}) failed (rc={p_b.returncode}).",
                file=sys.stderr,
            )
            bench_failed = True
    if bench_failed:
        sys.exit(1)


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        description="Export & Static-QDQ quantize ZheGuang desktop models for AMD/Intel/Qualcomm NPUs."
    )
    sub = p.add_subparsers(dest="command", required=True)

    for cmd_name, default_id, desc in [
        ("macbert4csc", "shibing624/macbert4csc-base-chinese", "Export MacBERT4CSC static-shape QDQ model (macbert4csc-npu-qdq.onnx)"),
        ("qideberta-csc", "Morton-Li/QiDeBERTa-CSC", "Export QiDeBERTa-CSC static-shape QDQ model (qideberta-csc-npu-qdq.onnx)"),
    ]:
        sp = sub.add_parser(cmd_name, help=desc)
        sp.add_argument("--model", default=default_id, help=f"HF repo ID or local checkpoint (default: {default_id})")
        sp.add_argument("--out", type=Path, required=True, help="Output directory (keep outside git repo)")
        sp.add_argument("--out-model-name", default="", help="Override output ONNX filename")
        sp.add_argument("--out-vocab-name", default="", help="Override output vocab filename")
        sp.add_argument("--seq-len", type=int, default=64, choices=[32, 64, 128], help="Static sequence length (default: 64)")
        sp.add_argument("--quant-preset", default="u16s8", choices=["u16s8", "u8s8", "s8s8"], help="QDQ preset (default: u16s8)")
        sp.add_argument("--opset", type=int, default=18, help="Initial PyTorch ONNX opset (default: 18; converted to 20 when Gelu fusion applies)")
        sp.add_argument("--mask-fill", type=float, default=-50.0, help="Finite attention mask fill value (default: -50.0)")
        sp.add_argument("--calib-file", type=Path, default=None, help="Optional UTF-8 Chinese calibration sentences file")
        sp.add_argument("--trust-remote-code", action="store_true", help="Allow custom HF model/tokenizer code")
        sp.add_argument("--skip-smoke", action="store_true", help="Skip CPU smoke inference")

    sp_q3 = sub.add_parser("qwen3-conv", help="Freeze & Static-QDQ quantize Qwen3-ASR conv_frontend.onnx")
    sp_q3.add_argument("--input", type=Path, default=_default_qwen3_conv_path(), help="Path to FP32 conv_frontend.onnx")
    sp_q3.add_argument("--out", type=Path, required=True, help="Output directory (keep outside git repo)")
    sp_q3.add_argument("--out-model-name", default="conv_frontend.npu.qdq.onnx", help="Output filename")
    sp_q3.add_argument("--frames", type=int, default=100, help="Static mel frame count (default: 100 -> Conv2D batch=1)")
    sp_q3.add_argument("--quant-preset", default="u8s8", choices=["u8s8", "u16s8", "s8s8"], help="QDQ preset (default: u8s8)")
    sp_q3.add_argument("--per-tensor", action="store_true", help="Disable per-channel weight quantization")
    sp_q3.add_argument("--calib-samples", type=int, default=24, help="Number of mel calibration samples (default: 24)")
    sp_q3.add_argument("--skip-smoke", action="store_true", help="Skip FP32 vs QDQ CPU accuracy check")

    sp_sv = sub.add_parser("sensevoice", help="Freeze & Static-QDQ quantize SenseVoice FP32 model.onnx")
    sp_sv.add_argument("--input", type=Path, required=True, help="Path to SenseVoice FP32 model.onnx")
    sp_sv.add_argument("--out", type=Path, required=True, help="Output directory (keep outside git repo)")
    sp_sv.add_argument("--out-model-name", default="model.npu.qdq.onnx", help="Output filename")
    sp_sv.add_argument("--frames", type=int, default=100, help="Static LFR frame count T (default: 100 ~= 6.0s)")
    sp_sv.add_argument("--quant-preset", default="u16s8", choices=["u16s8", "u8s8", "s8s8"], help="QDQ preset (default: u16s8)")
    sp_sv.add_argument("--per-tensor", action="store_true", help="Disable per-channel weight quantization")
    sp_sv.add_argument("--calib-wav", type=Path, default=None, help="Optional 16kHz PCM WAV for real speech calibration")
    sp_sv.add_argument("--calib-samples", type=int, default=16, help="Number of calibration samples (default: 16)")

    sp_gen = sub.add_parser("convert-onnx", help="Generic FP32 ONNX static-shape freezer + Static-QDQ converter")
    sp_gen.add_argument("--input", type=Path, required=True, help="Input FP32 ONNX file")
    sp_gen.add_argument("--out", type=Path, required=True, help="Output directory")
    sp_gen.add_argument("--out-model-name", default="", help="Override output filename")
    sp_gen.add_argument("--fix-dim", action="append", default=[], help="Fix symbolic dim, e.g. --fix-dim batch=1 --fix-dim T=100")
    sp_gen.add_argument("--quant-preset", default="u8s8", choices=["u8s8", "u16s8", "s8s8"], help="QDQ preset (default: u8s8)")
    sp_gen.add_argument("--per-tensor", action="store_true", help="Disable per-channel weight quantization")
    sp_gen.add_argument("--calib-samples", type=int, default=16, help="Number of calibration samples (default: 16)")

    sp_ver = sub.add_parser("verify", help="Verify & benchmark an exported ONNX via zheguang-cli npu-compile + npu-bench")
    sp_ver.add_argument("--cli", type=Path, required=True, help="Path to zheguang-cli.exe")
    sp_ver.add_argument("--model", type=Path, required=True, help="Exported Static-QDQ ONNX model")
    sp_ver.add_argument("--cache-dir", type=Path, required=True, help="Isolated cache/CWD directory (outside git repo)")
    sp_ver.add_argument("--ep", default="auto", help="EP to test (default: auto)")
    sp_ver.add_argument("--iters", type=int, default=20, help="Benchmark iterations (default: 20)")
    sp_ver.add_argument("--warmup", type=int, default=5, help="Warmup iterations (default: 5)")
    sp_ver.add_argument("--skip-bench", action="store_true", help="Pass --skip-bench to npu-compile")
    sp_ver.add_argument("--timeout", type=int, default=360, help="Subprocess timeout in seconds for npu-compile and each npu-bench run (default: 360)")

    return p


def main() -> None:
    bgm._configure_console_stdio()
    parser = build_parser()
    args = parser.parse_args()
    if args.command == "macbert4csc":
        cmd_csc(args, "shibing624/macbert4csc-base-chinese")
    elif args.command == "qideberta-csc":
        cmd_csc(args, "Morton-Li/QiDeBERTa-CSC")
    elif args.command == "qwen3-conv":
        cmd_qwen3_conv(args)
    elif args.command == "sensevoice":
        cmd_sensevoice(args)
    elif args.command == "convert-onnx":
        cmd_convert_onnx(args)
    elif args.command == "verify":
        cmd_verify(args)


if __name__ == "__main__":
    main()
