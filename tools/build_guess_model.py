#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
"""Export & INT8-quantize a Chinese Spelling Correction ONNX model for ZheGuang IME.

Supported upstream checkpoints (Apache-2.0):
  - shibing624/macbert4csc-base-chinese  -> macbert4csc-int8.onnx + vocab.txt
  - Morton-Li/QiDeBERTa-CSC              -> qideberta-csc-int8.onnx + qideberta-vocab.txt

Produces:
  - <out>/<model-name>.onnx   (dynamic UINT8 quantized ONNX, dynamic batch & seq axes)
  - <out>/<vocab-name>.txt    (single-token line-per-ID vocabulary compatible with BertVocab)

Also validates the exported ONNX ModelProto header and runs a quick CPU smoke test
with onnxruntime so the artifacts are verified before publishing to mirrors.

Example usage:
  pip install torch transformers onnx onnxruntime sentencepiece safetensors numpy
  python tools/build_guess_model.py --out ./guess_dist
  python tools/build_guess_model.py --model Morton-Li/QiDeBERTa-CSC --out ./guess_dist --opset 17
"""

from __future__ import annotations

import argparse
import hashlib
import shutil
import sys
import tempfile
from pathlib import Path

MODEL_FILE_NAME = "macbert4csc-int8.onnx"
VOCAB_FILE_NAME = "vocab.txt"
QIDEBERTA_MODEL_FILE_NAME = "qideberta-csc-int8.onnx"
QIDEBERTA_VOCAB_FILE_NAME = "qideberta-vocab.txt"
ONNX_HEADER_BYTES = 512
MIN_MODEL_BYTES = 20 * 1024 * 1024
MIN_VOCAB_BYTES = 10 * 1024
MIN_VOCAB_TOKENS = 10_000


def read_varint(buf: bytes, offset: int) -> tuple[int, int] | None:
    result = 0
    shift = 0
    idx = offset
    while idx < len(buf) and shift < 64:
        b = buf[idx]
        idx += 1
        result |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            return result, idx
        shift += 7
    return None


def is_valid_onnx_header(header: bytes, file_size: int, min_bytes: int = MIN_MODEL_BYTES) -> bool:
    """Byte-identical check to Kotlin OnnxHeaderValidator / C++ isValidOnnxHeader / Rust is_valid_onnx_header."""
    if len(header) < 16 or file_size < min_bytes:
        return False
    if header[0] in b"<{[ \n\r\t":
        return False
    offset = 0
    valid_fields = 0
    saw_ir_version = False
    while offset < len(header) and valid_fields < 16:
        pair = read_varint(header, offset)
        if pair is None:
            break
        tag, offset = pair
        if tag == 0:
            return False
        field_number = tag >> 3
        wire_type = tag & 0x07
        if not (1 <= field_number <= 32):
            return False
        if wire_type == 0:
            vpair = read_varint(header, offset)
            if vpair is None:
                break
            value, offset = vpair
            if field_number == 1:
                if not (1 <= value <= 100):
                    return False
                saw_ir_version = True
            valid_fields += 1
        elif wire_type == 1:
            if offset + 8 > len(header):
                break
            offset += 8
            valid_fields += 1
        elif wire_type == 2:
            lpair = read_varint(header, offset)
            if lpair is None:
                break
            length, offset = lpair
            if length > file_size:
                return False
            valid_fields += 1
            if length > len(header) - offset:
                break
            offset += length
        elif wire_type == 5:
            if offset + 4 > len(header):
                break
            offset += 4
            valid_fields += 1
        else:
            return False
    return saw_ir_version or valid_fields >= 2


def is_valid_vocab_file(path: Path) -> bool:
    if not path.is_file() or path.stat().st_size < MIN_VOCAB_BYTES:
        return False
    has_bert_unk = has_bert_cls = has_bert_sep = False
    has_sp_unk = has_sp_bos = has_sp_eos = False
    count = 0
    with path.open("r", encoding="utf-8", errors="replace") as f:
        for line in f:
            if count < 256:
                tok = line.strip()
                if tok == "[UNK]":
                    has_bert_unk = True
                elif tok == "[CLS]":
                    has_bert_cls = True
                elif tok == "[SEP]":
                    has_bert_sep = True
                elif tok == "<unk>":
                    has_sp_unk = True
                elif tok == "<s>":
                    has_sp_bos = True
                elif tok == "</s>":
                    has_sp_eos = True
            count += 1
    return count >= MIN_VOCAB_TOKENS and (
        (has_bert_unk and has_bert_cls and has_bert_sep)
        or (has_sp_unk and has_sp_bos and has_sp_eos)
    )


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def dump_vocab_txt(tokenizer, dest: Path) -> None:
    """Write a 1-token-per-line vocab.txt indexed strictly by token ID (works for BERT & SentencePiece)."""
    vocab_map = tokenizer.get_vocab()
    size = max(vocab_map.values()) + 1
    lines = ["<unused>"] * size
    for tok, idx in vocab_map.items():
        if 0 <= idx < size:
            # Strip newlines if any special piece contains whitespace control chars
            clean = tok.replace("\r", "").replace("\n", "")
            lines[idx] = clean if clean else "<unused>"
    with dest.open("w", encoding="utf-8", newline="\n") as f:
        for tok in lines:
            f.write(tok + "\n")


def export_and_quantize(
    model_id: str,
    out_dir: Path,
    opset: int,
    skip_smoke: bool,
    out_model_name: str = "",
    out_vocab_name: str = "",
    trust_remote_code: bool = False,
) -> None:
    try:
        import inspect
        import numpy as np
        import onnxruntime as ort
        from onnxruntime.quantization import QuantType, quantize_dynamic
        import torch
        from transformers import AutoModelForMaskedLM, AutoTokenizer
    except ImportError as exc:
        print(
            f"Missing dependency: {exc}\n"
            "Install required packages first:\n"
            "  pip install torch transformers onnx onnxruntime sentencepiece safetensors numpy",
            file=sys.stderr,
        )
        sys.exit(2)

    is_qideberta = "qideberta" in model_id.lower()
    if is_qideberta:
        trust_remote_code = True
    model_name = out_model_name or (QIDEBERTA_MODEL_FILE_NAME if is_qideberta else MODEL_FILE_NAME)
    vocab_name = out_vocab_name or (QIDEBERTA_VOCAB_FILE_NAME if is_qideberta else VOCAB_FILE_NAME)

    out_dir.mkdir(parents=True, exist_ok=True)
    final_onnx = out_dir / model_name
    final_vocab = out_dir / vocab_name

    print(f"[1/4] Loading model & tokenizer: {model_id} (trust_remote_code={trust_remote_code})")
    tokenizer = None
    try:
        tokenizer = AutoTokenizer.from_pretrained(model_id, trust_remote_code=trust_remote_code)
    except ImportError:
        if not is_qideberta:
            raise

    if tokenizer is None:
        # Fallback for QiDeBERTa-CSC on transformers>=5.x where SPMTokenizer was removed
        import sentencepiece as spm
        from huggingface_hub import hf_hub_download

        spm_path = (
            str(Path(model_id) / "spm.model")
            if Path(model_id).is_dir()
            else hf_hub_download(model_id, "spm.model")
        )
        sp = spm.SentencePieceProcessor()
        sp.load(spm_path)

        class _SpmFallbackTokenizer:
            def get_vocab(self):
                return {sp.id_to_piece(i): i for i in range(sp.get_piece_size())}

            def __call__(self, text: str, return_tensors: str = "pt"):
                raw = sp.encode_as_ids(text)
                if raw and sp.id_to_piece(raw[0]) == "▁":
                    raw = raw[1:]
                ids = [sp.bos_id(), *raw, sp.eos_id()]
                mask = [1] * len(ids)
                if return_tensors == "np":
                    return {
                        "input_ids": np.array([ids], dtype=np.int64),
                        "attention_mask": np.array([mask], dtype=np.int64),
                    }
                return {
                    "input_ids": torch.tensor([ids], dtype=torch.long),
                    "attention_mask": torch.tensor([mask], dtype=torch.long),
                }

            def convert_ids_to_tokens(self, ids):
                return [sp.id_to_piece(int(i)) for i in ids]

        tokenizer = _SpmFallbackTokenizer()

    model = AutoModelForMaskedLM.from_pretrained(model_id, trust_remote_code=trust_remote_code)
    model.eval()

    sig_params = set(inspect.signature(model.forward).parameters.keys())
    use_token_type_ids = "token_type_ids" in sig_params and not is_qideberta

    class LogitsOnlyWrapper(torch.nn.Module):
        def __init__(self, inner: torch.nn.Module, with_types: bool):
            super().__init__()
            self.inner = inner
            self.with_types = with_types

        def forward(self, input_ids, attention_mask, token_type_ids=None):
            if self.with_types and token_type_ids is not None:
                out = self.inner(
                    input_ids=input_ids,
                    attention_mask=attention_mask,
                    token_type_ids=token_type_ids,
                )
            else:
                out = self.inner(input_ids=input_ids, attention_mask=attention_mask)
            return out.logits if hasattr(out, "logits") else out[0]

    wrapper = LogitsOnlyWrapper(model, use_token_type_ids)
    wrapper.eval()

    with tempfile.TemporaryDirectory(prefix="zg_guess_export_") as tmp_str:
        tmp_dir = Path(tmp_str)
        if not is_qideberta:
            try:
                tokenizer.save_vocabulary(str(tmp_dir))
            except Exception:
                pass
        saved_vocab = tmp_dir / "vocab.txt"
        if saved_vocab.is_file():
            shutil.copy2(saved_vocab, final_vocab)
        else:
            dump_vocab_txt(tokenizer, final_vocab)
        if not is_valid_vocab_file(final_vocab):
            raise RuntimeError(f"Exported {final_vocab.name} failed validation")

        fp32_onnx = tmp_dir / "model_fp32.onnx"
        sample_text = "我的电脑花了。"
        encoded = tokenizer(sample_text, return_tensors="pt")
        input_ids = encoded["input_ids"]
        attention_mask = encoded["attention_mask"]

        if use_token_type_ids:
            token_type_ids = encoded.get("token_type_ids", torch.zeros_like(input_ids))
            export_args = (input_ids, attention_mask, token_type_ids)
            input_names = ["input_ids", "attention_mask", "token_type_ids"]
            dynamic_axes = {
                "input_ids": {0: "batch_size", 1: "sequence_length"},
                "attention_mask": {0: "batch_size", 1: "sequence_length"},
                "token_type_ids": {0: "batch_size", 1: "sequence_length"},
                "logits": {0: "batch_size", 1: "sequence_length"},
            }
        else:
            export_args = (input_ids, attention_mask)
            input_names = ["input_ids", "attention_mask"]
            dynamic_axes = {
                "input_ids": {0: "batch_size", 1: "sequence_length"},
                "attention_mask": {0: "batch_size", 1: "sequence_length"},
                "logits": {0: "batch_size", 1: "sequence_length"},
            }

        print(f"[2/4] Exporting FP32 ONNX (opset {opset}, inputs={input_names}) -> {fp32_onnx}")
        export_kwargs = dict(
            input_names=input_names,
            output_names=["logits"],
            dynamic_axes=dynamic_axes,
            opset_version=opset,
            do_constant_folding=True,
        )
        # Prefer legacy TorchScript exporter on PyTorch 2.5+ for reliable dynamic-axes BERT/DeBERTa graphs
        if "dynamo" in inspect.signature(torch.onnx.export).parameters:
            export_kwargs["dynamo"] = False
        with torch.no_grad():
            torch.onnx.export(wrapper, export_args, str(fp32_onnx), **export_kwargs)

        print(f"[3/4] Running dynamic UINT8 quantization -> {final_onnx}")
        quantize_dynamic(
            model_input=str(fp32_onnx),
            model_output=str(final_onnx),
            weight_type=QuantType.QUInt8,
        )

    size = final_onnx.stat().st_size
    with final_onnx.open("rb") as f:
        header = f.read(ONNX_HEADER_BYTES)
    if not is_valid_onnx_header(header, size, min_bytes=1024 * 1024):
        raise RuntimeError("Quantized ONNX failed ModelProto header verification")

    if not skip_smoke:
        print("[4/4] Running ONNX Runtime smoke test…")
        sess = ort.InferenceSession(str(final_onnx), providers=["CPUExecutionProvider"])
        input_names_ort = {i.name for i in sess.get_inputs()}
        for sentence in ["我的电脑花了。", "今天新情很好。", "明天早上起穿。", "帮我点个外买。"]:
            enc = tokenizer(sentence, return_tensors="np")
            feeds = {
                "input_ids": enc["input_ids"].astype(np.int64),
                "attention_mask": enc["attention_mask"].astype(np.int64),
            }
            if "token_type_ids" in input_names_ort:
                feeds["token_type_ids"] = enc.get(
                    "token_type_ids", np.zeros_like(enc["input_ids"])
                ).astype(np.int64)
            logits = sess.run(None, feeds)[0][0]
            pred_ids = logits.argmax(axis=-1)[1:-1]
            pred_text = "".join(tokenizer.convert_ids_to_tokens(pred_ids)).replace("▁", "")
            print(f"  {sentence} -> {pred_text}")

    print("\nArtifacts ready:")
    print(
        f"  {final_onnx}  ({size / (1024 * 1024):.1f} MB, sha256={sha256_file(final_onnx)})"
    )
    vocab_size = final_vocab.stat().st_size
    print(
        f"  {final_vocab} ({vocab_size / 1024:.1f} KB, sha256={sha256_file(final_vocab)})"
    )


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Export & quantize a Chinese CSC ONNX model for ZheGuang IME '智能预测'."
    )
    parser.add_argument(
        "--model",
        default="shibing624/macbert4csc-base-chinese",
        help="HuggingFace model id or local checkpoint directory (e.g. Morton-Li/QiDeBERTa-CSC)",
    )
    parser.add_argument(
        "--out",
        type=Path,
        required=True,
        help="Output directory receiving exported ONNX and vocab file",
    )
    parser.add_argument(
        "--out-model-name",
        default="",
        help="Override output ONNX filename",
    )
    parser.add_argument(
        "--out-vocab-name",
        default="",
        help="Override output vocab filename",
    )
    parser.add_argument(
        "--opset",
        type=int,
        default=17,
        help="ONNX opset version (default: 17)",
    )
    parser.add_argument(
        "--trust-remote-code",
        action="store_true",
        help="Allow custom modeling/tokenizer code (auto-enabled for QiDeBERTa-CSC)",
    )
    parser.add_argument(
        "--skip-smoke",
        action="store_true",
        help="Skip ONNX Runtime inference smoke test",
    )
    args = parser.parse_args()
    export_and_quantize(
        args.model,
        args.out,
        args.opset,
        args.skip_smoke,
        out_model_name=args.out_model_name,
        out_vocab_name=args.out_vocab_name,
        trust_remote_code=args.trust_remote_code,
    )


if __name__ == "__main__":
    main()
