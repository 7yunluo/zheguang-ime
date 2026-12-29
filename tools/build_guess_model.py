#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
"""Export & INT8-quantize a Chinese Spelling Correction ONNX model for ZheGuang IME.

Supported upstream checkpoints (Apache-2.0):
  - shibing624/macbert4csc-base-chinese  -> macbert4csc-int8.onnx + vocab.txt
  - Morton-Li/QiDeBERTa-CSC              -> qideberta-csc-int8.onnx + qideberta-vocab.txt

Produces:
  - <out>/<model-name>.onnx   (dynamic UINT8 quantized ONNX, dynamic batch & seq axes;
                               or static-shape QDQ INT8/A16W8 ONNX when --npu-qdq is set)
  - <out>/<vocab-name>.txt    (single-token line-per-ID vocabulary compatible with BertVocab)

Also validates the exported ONNX ModelProto header and runs a quick CPU smoke test
with onnxruntime so the artifacts are verified before publishing to mirrors.

Example usage:
  pip install torch transformers onnx onnxruntime sentencepiece safetensors numpy
  python tools/build_guess_model.py --out ./guess_dist
  python tools/build_guess_model.py --out ./guess_dist --npu-qdq --seq-len 64
  python tools/build_guess_model.py --model Morton-Li/QiDeBERTa-CSC --out ./guess_dist --opset 17
  python tools/build_guess_model.py --model Morton-Li/QiDeBERTa-CSC --out ./guess_dist --npu-qdq --seq-len 64
"""

from __future__ import annotations

import argparse
import contextlib
import hashlib
import math
import os
import shutil
import sys
import tempfile
from pathlib import Path

MODEL_FILE_NAME = "macbert4csc-int8.onnx"
NPU_MODEL_FILE_NAME = "macbert4csc-npu-qdq.onnx"
VOCAB_FILE_NAME = "vocab.txt"
QIDEBERTA_MODEL_FILE_NAME = "qideberta-csc-int8.onnx"
QIDEBERTA_NPU_MODEL_FILE_NAME = "qideberta-csc-npu-qdq.onnx"
QIDEBERTA_VOCAB_FILE_NAME = "qideberta-vocab.txt"
ONNX_HEADER_BYTES = 512
MIN_MODEL_BYTES = 20 * 1024 * 1024
MIN_VOCAB_BYTES = 10 * 1024
MIN_VOCAB_TOKENS = 10_000

# Default Chinese IME calibration corpus (varying lengths, everyday chat, office, tech, typos)
DEFAULT_NPU_CALIB_SENTENCES = [
    "今天天气真好，我们去公园玩吧。",
    "我想买一台新电脑，用来写代码和剪辑视频。",
    "明天早上八点半在公司楼下集合，不要迟到。",
    "这个问题我已经排查了一整天，终于找到根因了。",
    "帮我点一份外卖，不要放香菜，微辣就行。",
    "周末打算和朋友一起去爬山，顺便拍点风景照。",
    "请在会议开始前把这份报告发到项目群里。",
    "最近工作比较忙，下班回家只想好好休息一下。",
    "这款输入法的整句纠错和语音输入都挺好用的。",
    "你那边网络卡不卡，刚刚语音好像断了一下。",
    "我们下周二下午三点开一次技术评审会。",
    "地铁站门口人太多了，我等下一班车吧。",
    "今天天汽真好，我们去公园玩吧。",
    "我想买一台新电恼。",
    "我的电脑花了。",
    "今天新情很好。",
    "明天早上起穿。",
    "帮我点个外买。",
    "谢谢你的帮忙，改天请你吃饭。",
    "这件事情我们需要再仔细核对一下数据。",
    "手机电量只剩百分之十了，赶紧找个充电器。",
    "人工智能和大模型技术正在快速改变软件开发方式。",
    "本地神经网络处理器可以显著降低推理延迟和功耗。",
    "北京的秋天很短暂，银杏叶黄了之后特别好看。",
    "刚才快递员打电话说包裹已经放到驿站了。",
    "如果方便的话，能不能帮我把门顺手带上。",
    "这个接口返回超时，需要检查一下后台服务日志。",
    "电影还有十分钟开场，我们赶紧去取票吧。",
    "学习一门新语言最重要的是每天坚持练习。",
    "医院挂号可以直接在小程序上提前预约。",
    "春运火车票明天上午十点准时开抢。",
    "这份合同的条款我已经让法务同事看过了。",
    "昨晚下了一场大雨，今天空气格外清新。",
    "请确认收货地址和联系电话是否填写正确。",
    "我刚把最新的代码提交到仓库里了，你有空帮忙看下。",
    "超市今晚打折，顺路买点水果和牛奶回去。",
    "会议纪要已经整理完毕，附件请查收。",
    "他说话总是慢条斯理的，但逻辑非常清晰。",
    "这次版本更新修复了好几个偶发崩溃的问题。",
    "冬天室内太干燥了，得把加湿器打开。",
    "晚上想吃火锅还是烧烤，你来决定吧。",
    "这个算法在边界条件下会出现精度损失。",
    "图书馆周末开放时间是从早上九点到晚上九点。",
    "别忘了带身份证和登机牌，安检排队挺慢的。",
    "我已经把缓存清理掉了，重新启动后应该就正常了。",
    "你推荐的那本书我读完一半了，写得很精彩。",
    "孩子今天在学校表现不错，老师还表扬了他。",
    "咖啡不要加糖，加一点燕麦奶就可以了。",
]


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


def _configure_console_stdio() -> None:
    """Configure stdout/stderr for UTF-8 with replacement fallback on Windows codepages."""
    for stream in (sys.stdout, sys.stderr):
        reconfig = getattr(stream, "reconfigure", None)
        if callable(reconfig):
            try:
                reconfig(encoding="utf-8", errors="replace")
            except Exception:
                try:
                    reconfig(errors="replace")
                except Exception:
                    pass


def safe_print(*args, file=None, sep: str = " ", end: str = "\n", flush: bool = False) -> None:
    """Print text safely even if stdout/stderr uses a legacy non-UTF-8 Windows codepage."""
    stream = sys.stdout if file is None else file
    text = sep.join(str(a) for a in args) + end
    try:
        stream.write(text)
    except UnicodeEncodeError:
        enc = getattr(stream, "encoding", None) or "ascii"
        safe_text = text.encode(enc, errors="replace").decode(enc, errors="replace")
        stream.write(safe_text)
    if flush:
        stream.flush()


@contextlib.contextmanager
def atomic_file_output(dest: Path):
    """Yield a unique temporary path in dest's directory and atomically replace dest on success."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{dest.name}.", suffix=".tmp", dir=str(dest.parent))
    os.close(fd)
    tmp_path = Path(tmp_name)
    try:
        yield tmp_path
        os.replace(str(tmp_path), str(dest))
    except BaseException:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


def ensure_unique_node_names(model) -> int:
    """Assign deterministic unique names to any unnamed ONNX graph nodes (n.name == '')."""
    g = model.graph
    used = {n.name for n in g.node if n.name}
    renamed = 0
    for idx, n in enumerate(g.node):
        if n.name:
            continue
        base = f"{n.op_type or 'Node'}_unnamed_{idx}"
        cand = base
        suffix = 1
        while cand in used:
            cand = f"{base}_{suffix}"
            suffix += 1
        n.name = cand
        used.add(cand)
        renamed += 1
    return renamed


# Pure elementwise / shape / boolean ops allowed inside attention_mask preparation chains.
# Live transformer compute ops (MatMul, Gemm, Conv, Softmax, LayerNormalization, Gelu, Erf, ...)
# are deliberately omitted, and propagation additionally requires EVERY input of the node to be
# either already in mask_prep_tensors or a graph constant/initializer (never a live activation).
_PURE_MASK_PREP_OPS = frozenset(
    {
        "Cast",
        "Unsqueeze",
        "Squeeze",
        "Reshape",
        "Expand",
        "Tile",
        "Slice",
        "Transpose",
        "Concat",
        "Shape",
        "ConstantOfShape",
        "Range",
        "Gather",
        "Flatten",
        "Identity",
        "Pad",
        "Sub",
        "Mul",
        "Add",
        "Div",
        "Neg",
        "Abs",
        "Reciprocal",
        "Not",
        "And",
        "Or",
        "Equal",
        "Greater",
        "Less",
        "GreaterOrEqual",
        "LessOrEqual",
        "Where",
        "Clip",
        "Min",
        "Max",
    }
)


def collect_npu_qdq_excluded_nodes(model) -> list[str]:
    """Collect node names to exclude from Static-QDQ quantization on CSC transformer models.

    Assigns deterministic unique names to any unnamed nodes first so '' never enters
    nodes_to_exclude. Excludes integer input / embedding index ops (Gather, Cast, Unsqueeze)
    and pure attention_mask preparation chains (e.g. attention_mask -> Cast -> Sub -> Mul ->
    Unsqueeze), strictly stopping before any node that combines mask tensors with live
    transformer activations (e.g. Add(attn_scores, ext_mask), Where(cond, fill, attn_scores),
    Mul(attn_scores, mask), Softmax).
    """
    ensure_unique_node_names(model)
    g = model.graph

    base_excl_ops = {"Gather", "Cast", "Unsqueeze"}
    excl: set[str] = {n.name for n in g.node if n.op_type in base_excl_ops and n.name}

    # Collect constant tensors (initializers, Constant outputs, and pure constant-only chains)
    const_tensors: set[str] = {init.name for init in g.initializer if init.name}
    const_changed = True
    while const_changed:
        const_changed = False
        for n in g.node:
            if n.op_type == "Constant":
                for o in n.output:
                    if o and o not in const_tensors:
                        const_tensors.add(o)
                        const_changed = True
            elif n.op_type in _PURE_MASK_PREP_OPS:
                non_empty_inputs = [i for i in n.input if i]
                if non_empty_inputs and all(i in const_tensors for i in non_empty_inputs):
                    for o in n.output:
                        if o and o not in const_tensors:
                            const_tensors.add(o)
                            const_changed = True

    mask_prep_tensors: set[str] = set()
    if any(inp.name == "attention_mask" for inp in g.input):
        mask_prep_tensors.add("attention_mask")

    # Propagate mask_prep_tensors independently of whether n.name is already in excl!
    changed = True
    while changed:
        changed = False
        for n in g.node:
            if n.op_type not in _PURE_MASK_PREP_OPS:
                continue
            non_empty_inputs = [i for i in n.input if i]
            if not non_empty_inputs:
                continue
            if not any(i in mask_prep_tensors for i in non_empty_inputs):
                continue
            # Require every non-empty input to be constant or mask-prep (never a live activation)
            if not all((i in mask_prep_tensors or i in const_tensors) for i in non_empty_inputs):
                continue
            if n.name and n.name not in excl:
                excl.add(n.name)
                changed = True
            for o in n.output:
                if o and o not in mask_prep_tensors:
                    mask_prep_tensors.add(o)
                    changed = True

    return sorted(name for name in excl if name)


_MASK_CLAMP_PASSTHROUGH_OPS = frozenset(
    {
        "Cast",
        "Unsqueeze",
        "Squeeze",
        "Reshape",
        "Expand",
        "Tile",
        "Slice",
        "Transpose",
        "Identity",
        "Concat",
        "Pad",
    }
)
_MASK_CLAMP_TARGET_OPS = frozenset(
    {
        "Mul",
        "Add",
        "Sub",
        "Where",
        "Clip",
        "Min",
        "Max",
        "Scatter",
        "ScatterND",
        "ScatterElements",
        "ConstantOfShape",
    }
)
_MASK_CLAMP_DISALLOWED_OPS = frozenset(
    {
        "MatMul",
        "Gemm",
        "Conv",
        "ConvTranspose",
        "Gather",
        "GatherElements",
        "GatherND",
        "LayerNormalization",
        "BatchNormalization",
        "InstanceNormalization",
        "GroupNormalization",
        "LSTM",
        "GRU",
        "RNN",
    }
)


def _tensor_feeds_mask_or_bias_op(tensor_name: str, cons_map: dict[str, list]) -> bool:
    """Return True if tensor_name reaches a mask-prep / attention-bias op via optional shape/cast hops."""
    if not tensor_name:
        return False
    visited: set[str] = {tensor_name}
    queue: list[str] = [tensor_name]
    saw_target = False
    while queue:
        cur = queue.pop(0)
        for n in cons_map.get(cur, []):
            op = n.op_type
            if op in _MASK_CLAMP_DISALLOWED_OPS:
                return False
            if op in _MASK_CLAMP_TARGET_OPS:
                saw_target = True
            elif op in _MASK_CLAMP_PASSTHROUGH_OPS:
                for o in n.output:
                    if o and o not in visited:
                        visited.add(o)
                        queue.append(o)
    return saw_target


def clamp_attention_mask_fill(
    model_path: Path | str | object,
    mask_fill: float = -50.0,
    threshold: float = -1e4,
) -> int:
    """Clamp extreme negative attention-mask float constants (<= -1e4) to mask_fill.

    Architecture- and transformers-version-agnostic post-export pass covering BERT,
    RoBERTa, DeBERTa/QiDeBERTa, etc. Scans graph initializers, Constant nodes, and
    ConstantOfShape fill attributes consumed by mask-prep / attention-bias ops, clamping
    values <= threshold (e.g. -10000.0, -1e9, -3.4e38, -65504.0, -inf) to mask_fill.

    Accepts either an ONNX file Path/str (loaded and atomically rewritten if modified)
    or an in-memory onnx.ModelProto (mutated in place). Returns number of tensors clamped.
    """
    import numpy as np
    import onnx
    from onnx import AttributeProto, TensorProto, numpy_helper

    is_path = isinstance(model_path, (str, Path))
    path_obj = Path(model_path) if is_path else None
    model = onnx.load(str(path_obj)) if is_path else model_path
    g = model.graph

    if mask_fill <= threshold:
        return 0

    cons_map: dict[str, list] = {}
    for n in g.node:
        for inp in n.input:
            if inp:
                cons_map.setdefault(inp, []).append(n)

    float_elem_types = {TensorProto.FLOAT, TensorProto.FLOAT16, TensorProto.DOUBLE}

    def _clamp_tensor_proto(tp: TensorProto) -> bool:
        if tp.data_type not in float_elem_types:
            return False
        if tp.data_location == TensorProto.EXTERNAL:
            return False
        try:
            arr = numpy_helper.to_array(tp)
        except Exception:
            return False
        if arr.size == 0 or not np.issubdtype(arr.dtype, np.floating):
            return False
        bad = (arr <= threshold) & (arr < mask_fill)
        if not np.any(bad):
            return False
        clamped_arr = np.where(bad, np.asarray(mask_fill, dtype=arr.dtype), arr)
        new_tp = numpy_helper.from_array(clamped_arr, name=tp.name)
        tp.CopyFrom(new_tp)
        return True

    clamped_count = 0

    # 1. Graph initializers feeding mask/bias ops
    for init in g.initializer:
        if init.data_type not in float_elem_types:
            continue
        if not _tensor_feeds_mask_or_bias_op(init.name, cons_map):
            continue
        if _clamp_tensor_proto(init):
            clamped_count += 1

    # 2. Constant and ConstantOfShape nodes feeding mask/bias ops
    for n in g.node:
        if n.op_type == "Constant":
            if not any(_tensor_feeds_mask_or_bias_op(o, cons_map) for o in n.output):
                continue
            for attr in n.attribute:
                if attr.name == "value" and attr.type == AttributeProto.TENSOR:
                    if _clamp_tensor_proto(attr.t):
                        clamped_count += 1
                elif attr.name == "value_float" and attr.type == AttributeProto.FLOAT:
                    if attr.f <= threshold and attr.f < mask_fill:
                        attr.f = float(mask_fill)
                        clamped_count += 1
                elif attr.name == "value_floats" and attr.type == AttributeProto.FLOATS:
                    vals = list(attr.floats)
                    if any(v <= threshold and v < mask_fill for v in vals):
                        del attr.floats[:]
                        attr.floats.extend(
                            float(mask_fill) if (v <= threshold and v < mask_fill) else v for v in vals
                        )
                        clamped_count += 1
        elif n.op_type == "ConstantOfShape":
            if not any(_tensor_feeds_mask_or_bias_op(o, cons_map) for o in n.output):
                continue
            for attr in n.attribute:
                if attr.name == "value" and attr.type == AttributeProto.TENSOR:
                    if _clamp_tensor_proto(attr.t):
                        clamped_count += 1

    if is_path and clamped_count > 0:
        with atomic_file_output(path_obj) as tmp_out:
            onnx.save(model, str(tmp_out))

    return clamped_count


def _extract_scalar_constants(graph) -> dict[str, float]:
    """Map tensor name -> scalar finite float value for initializers, Constants, and Cast/Reshape hops."""
    import numpy as np
    from onnx import AttributeProto, numpy_helper

    consts: dict[str, float] = {}

    def _try_scalar(arr) -> float | None:
        arr = np.asarray(arr)
        if arr.size != 1:
            return None
        if not (np.issubdtype(arr.dtype, np.floating) or np.issubdtype(arr.dtype, np.integer)):
            return None
        val = float(arr.reshape(-1)[0])
        return val if math.isfinite(val) else None

    for init in graph.initializer:
        if not init.name:
            continue
        try:
            v = _try_scalar(numpy_helper.to_array(init))
        except Exception:
            v = None
        if v is not None:
            consts[init.name] = v

    for n in graph.node:
        if n.op_type == "Constant" and len(n.output) == 1 and n.output[0]:
            v = None
            for attr in n.attribute:
                if attr.name == "value" and attr.type == AttributeProto.TENSOR:
                    try:
                        v = _try_scalar(numpy_helper.to_array(attr.t))
                    except Exception:
                        v = None
                elif attr.name == "value_float" and attr.type == AttributeProto.FLOAT:
                    v = float(attr.f) if math.isfinite(attr.f) else None
                elif attr.name == "value_floats" and attr.type == AttributeProto.FLOATS and len(attr.floats) == 1:
                    val = float(attr.floats[0])
                    v = val if math.isfinite(val) else None
                elif attr.name == "value_int" and attr.type == AttributeProto.INT:
                    v = float(attr.i)
                elif attr.name == "value_ints" and attr.type == AttributeProto.INTS and len(attr.ints) == 1:
                    v = float(attr.ints[0])
            if v is not None:
                consts[n.output[0]] = v

    changed = True
    while changed:
        changed = False
        for n in graph.node:
            if n.op_type in ("Cast", "Identity", "Unsqueeze", "Squeeze", "Reshape"):
                if n.input and n.input[0] in consts and len(n.output) == 1 and n.output[0]:
                    if n.output[0] not in consts:
                        consts[n.output[0]] = consts[n.input[0]]
                        changed = True
    return consts


def _find_decomposed_gelu_chains(graph) -> list[tuple[str, str, list]]:
    """Find exact, safe decomposed GELU subgraphs in an ONNX GraphProto.

    Matches both Div(x, sqrt(2)) and Mul(x, 1/sqrt(2)) decompositions with verified
    numeric constants (sqrt(2), 1/sqrt(2), 1.0, 0.5) and verifies single-consumer &
    non-graph-output invariants for every intermediate node that will be removed.
    """
    sqrt2 = math.sqrt(2.0)
    inv_sqrt2 = 1.0 / sqrt2
    atol = 5e-4

    consts = _extract_scalar_constants(graph)
    graph_outputs = {o.name for o in graph.output if o.name}
    prod = {o: n for n in graph.node for o in n.output if o}
    cons: dict[str, list] = {}
    for n in graph.node:
        for inp in n.input:
            if inp:
                cons.setdefault(inp, []).append(n)

    def _is_const_close(name: str, target: float) -> bool:
        return name in consts and abs(consts[name] - target) <= atol

    def _is_removable_intermediate(node, expected_consumer) -> bool:
        if len(node.output) != 1:
            return False
        out = node.output[0]
        if not out or out in graph_outputs:
            return False
        node_cons = cons.get(out, [])
        return len(node_cons) == 1 and node_cons[0] is expected_consumer

    chains: list[tuple[str, str, list]] = []
    claimed: set[int] = set()

    for erf_node in graph.node:
        if erf_node.op_type != "Erf" or len(erf_node.input) != 1 or len(erf_node.output) != 1:
            continue

        scale_node = prod.get(erf_node.input[0])
        if scale_node is None or len(scale_node.input) != 2:
            continue
        if not _is_removable_intermediate(scale_node, erf_node):
            continue

        x_name = ""
        if scale_node.op_type == "Div":
            if _is_const_close(scale_node.input[1], sqrt2):
                x_name = scale_node.input[0]
        elif scale_node.op_type == "Mul":
            if _is_const_close(scale_node.input[1], inv_sqrt2):
                x_name = scale_node.input[0]
            elif _is_const_close(scale_node.input[0], inv_sqrt2):
                x_name = scale_node.input[1]
        if not x_name:
            continue

        erf_out = erf_node.output[0]
        erf_cons = cons.get(erf_out, [])
        if len(erf_cons) != 1 or erf_cons[0].op_type != "Add":
            continue
        add_node = erf_cons[0]
        if not _is_removable_intermediate(erf_node, add_node) or len(add_node.input) != 2:
            continue
        if not (
            (add_node.input[0] == erf_out and _is_const_close(add_node.input[1], 1.0))
            or (add_node.input[1] == erf_out and _is_const_close(add_node.input[0], 1.0))
        ):
            continue

        add_out = add_node.output[0]
        add_cons = cons.get(add_out, [])
        if len(add_cons) != 1 or add_cons[0].op_type != "Mul":
            continue
        mul1_node = add_cons[0]
        if (
            not _is_removable_intermediate(add_node, mul1_node)
            or len(mul1_node.input) != 2
            or len(mul1_node.output) != 1
        ):
            continue

        if mul1_node.input[0] == add_out:
            m1_other = mul1_node.input[1]
        elif mul1_node.input[1] == add_out:
            m1_other = mul1_node.input[0]
        else:
            continue

        chain: list | None = None
        out_name = ""

        # Tree A: Mul(x, 1 + erf) -> Mul(., 0.5)
        if m1_other == x_name:
            m1_out = mul1_node.output[0]
            m1_cons = cons.get(m1_out, [])
            if len(m1_cons) == 1 and m1_cons[0].op_type == "Mul":
                mul2_node = m1_cons[0]
                if (
                    _is_removable_intermediate(mul1_node, mul2_node)
                    and len(mul2_node.input) == 2
                    and len(mul2_node.output) == 1
                ):
                    m2_other = mul2_node.input[1] if mul2_node.input[0] == m1_out else (
                        mul2_node.input[0] if mul2_node.input[1] == m1_out else ""
                    )
                    if m2_other and _is_const_close(m2_other, 0.5):
                        chain = [scale_node, erf_node, add_node, mul1_node, mul2_node]
                        out_name = mul2_node.output[0]

        # Tree B: Mul(1 + erf, 0.5) -> Mul(., x)
        if chain is None and _is_const_close(m1_other, 0.5):
            m1_out = mul1_node.output[0]
            m1_cons = cons.get(m1_out, [])
            if len(m1_cons) == 1 and m1_cons[0].op_type == "Mul":
                mul2_node = m1_cons[0]
                if (
                    _is_removable_intermediate(mul1_node, mul2_node)
                    and len(mul2_node.input) == 2
                    and len(mul2_node.output) == 1
                ):
                    m2_other = mul2_node.input[1] if mul2_node.input[0] == m1_out else (
                        mul2_node.input[0] if mul2_node.input[1] == m1_out else ""
                    )
                    if m2_other == x_name:
                        chain = [scale_node, erf_node, add_node, mul1_node, mul2_node]
                        out_name = mul2_node.output[0]

        # Tree C: pre_mul = Mul(x, 0.5), mul1 = Mul(pre_mul, 1 + erf)
        if chain is None:
            pre_mul = prod.get(m1_other)
            if (
                pre_mul is not None
                and pre_mul.op_type == "Mul"
                and len(pre_mul.input) == 2
                and _is_removable_intermediate(pre_mul, mul1_node)
            ):
                if (
                    (pre_mul.input[0] == x_name and _is_const_close(pre_mul.input[1], 0.5))
                    or (pre_mul.input[1] == x_name and _is_const_close(pre_mul.input[0], 0.5))
                ):
                    chain = [scale_node, erf_node, add_node, pre_mul, mul1_node]
                    out_name = mul1_node.output[0]

        if chain is None or not out_name:
            continue
        if any(id(cn) in claimed for cn in chain):
            continue
        for cn in chain:
            claimed.add(id(cn))
        chains.append((x_name, out_name, chain))

    return chains


def replace_decomposed_gelu_with_opset20_gelu(model) -> int:
    """Replace verified decomposed GELU chains with native opset-20 Gelu safely.

    Uses onnx.version_converter.convert_version(model, 20) when upgrading from opset < 20
    (preserving opset-18 schema migrations such as ReduceMean/ReduceMax/Split axes), validates
    exact constants (sqrt(2), 1/sqrt(2), 1.0, 0.5), verifies single-consumer & non-graph-output
    invariants on every removed intermediate node, and validates the resulting graph with
    onnx.checker.check_model.
    """
    import onnx
    from onnx import TensorProto, checker, helper, version_converter

    initial_chains = _find_decomposed_gelu_chains(model.graph)
    if not initial_chains:
        return 0

    cur_opset = max(
        (op.version for op in model.opset_import if op.domain in ("", "ai.onnx")),
        default=0,
    )
    if cur_opset < 20:
        work = version_converter.convert_version(model, 20)
    else:
        work = onnx.ModelProto()
        work.CopyFrom(model)

    g = work.graph
    chains = _find_decomposed_gelu_chains(g)
    if not chains:
        return 0

    existing_names = {n.name for n in g.node if n.name}
    to_remove: set[int] = set()
    removed_inputs: set[str] = set()
    insert_at: dict[int, object] = {}
    name_idx = 0

    for x_name, out_name, chain in chains:
        for cn in chain:
            to_remove.add(id(cn))
            removed_inputs.update(i for i in cn.input if i)
        gelu_name = f"Gelu_{name_idx}"
        while gelu_name in existing_names:
            name_idx += 1
            gelu_name = f"Gelu_{name_idx}"
        existing_names.add(gelu_name)
        name_idx += 1
        insert_at[id(chain[-1])] = helper.make_node(
            "Gelu", inputs=[x_name], outputs=[out_name], name=gelu_name
        )

    rebuilt = []
    for n in g.node:
        nid = id(n)
        if nid in insert_at:
            rebuilt.append(insert_at[nid])
        elif nid not in to_remove:
            rebuilt.append(n)
    del g.node[:]
    g.node.extend(rebuilt)

    # Prune now-unused Constant / Cast(Constant) nodes & initializers left by removed GELU chains
    prune_changed = True
    while prune_changed:
        prune_changed = False
        used_tensors: set[str] = {o.name for o in g.output if o.name}
        for n in g.node:
            used_tensors.update(i for i in n.input if i)
        kept_nodes = []
        for n in g.node:
            if (
                n.op_type in ("Constant", "Cast", "Identity", "Unsqueeze", "Squeeze", "Reshape")
                and n.output
                and all((o in removed_inputs and o not in used_tensors) for o in n.output)
            ):
                removed_inputs.update(i for i in n.input if i)
                prune_changed = True
                continue
            kept_nodes.append(n)
        if prune_changed:
            del g.node[:]
            g.node.extend(kept_nodes)

    used_tensors = {o.name for o in g.output if o.name}
    for n in g.node:
        used_tensors.update(i for i in n.input if i)
    kept_inits = [
        init
        for init in g.initializer
        if not (init.name in removed_inputs and init.name not in used_tensors)
    ]
    del g.initializer[:]
    g.initializer.extend(kept_inits)

    for op in work.opset_import:
        if op.domain in ("", "ai.onnx") and op.version < 20:
            op.version = 20
    if work.ir_version < 10:
        work.ir_version = 10

    has_external = any(t.data_location == TensorProto.EXTERNAL for t in work.graph.initializer)
    if not has_external:
        checker.check_model(work)

    model.CopyFrom(work)
    return len(chains)


def load_calibration_sentences(calib_file: Path | None) -> list[str]:
    if calib_file is None:
        return list(DEFAULT_NPU_CALIB_SENTENCES)
    lines = [
        ln.strip()
        for ln in calib_file.read_text(encoding="utf-8").splitlines()
        if ln.strip() and not ln.strip().startswith("#")
    ]
    if not lines:
        raise ValueError(f"Calibration file {calib_file} contains no non-empty sentences")
    return lines


def encode_static_padded(tokenizer, text: str, seq_len: int, use_token_type_ids: bool):
    import numpy as np

    if seq_len < 2:
        raise ValueError(f"seq_len must be >= 2, got {seq_len}")

    enc = tokenizer(text, return_tensors="np")
    full_ids = np.asarray(enc["input_ids"], dtype=np.int64)[0]
    full_mask = np.asarray(enc["attention_mask"], dtype=np.int64)[0]
    if len(full_ids) > seq_len:
        # Preserve closing separator token ([SEP] / </s>) on truncation
        raw_ids = np.concatenate([full_ids[: seq_len - 1], full_ids[-1:]])
        raw_mask = np.concatenate([full_mask[: seq_len - 1], full_mask[-1:]])
    else:
        raw_ids = full_ids
        raw_mask = full_mask
    ids = np.zeros((1, seq_len), dtype=np.int64)
    mask = np.zeros((1, seq_len), dtype=np.int64)
    n = len(raw_ids)
    ids[0, :n] = raw_ids
    mask[0, :n] = raw_mask
    out = {"input_ids": ids, "attention_mask": mask}
    if use_token_type_ids:
        full_types = np.asarray(
            enc.get("token_type_ids", np.zeros_like(enc["input_ids"])), dtype=np.int64
        )[0]
        if len(full_types) > seq_len:
            raw_types = np.concatenate([full_types[: seq_len - 1], full_types[-1:]])
        else:
            raw_types = full_types
        types = np.zeros((1, seq_len), dtype=np.int64)
        types[0, :n] = raw_types
        out["token_type_ids"] = types
    return out, n


def verify_static_qdq_onnx(path: Path, expected_seq_len: int) -> dict[str, int]:
    import onnx

    m = onnx.load(str(path), load_external_data=False)
    for inp in m.graph.input:
        dims = [d.dim_value for d in inp.type.tensor_type.shape.dim]
        if any(d <= 0 for d in dims) or (len(dims) >= 2 and dims[1] != expected_seq_len):
            raise RuntimeError(
                f"Static-QDQ validation failed: input '{inp.name}' has non-static or mismatched dims {dims} (expected seq_len={expected_seq_len})"
            )
    dyn_ops = sum(
        1 for n in m.graph.node if n.op_type in ("DynamicQuantizeLinear", "MatMulInteger", "DynamicQuantizeMatMul")
    )
    qdq_ops = sum(1 for n in m.graph.node if n.op_type in ("QuantizeLinear", "DequantizeLinear"))
    if dyn_ops > 0 or qdq_ops == 0:
        raise RuntimeError(
            f"Static-QDQ validation failed: dynamic_quant_ops={dyn_ops}, qdq_ops={qdq_ops}"
        )
    return {"total_nodes": len(m.graph.node), "qdq_ops": qdq_ops, "dynamic_quant_ops": dyn_ops}


def export_and_quantize(
    model_id: str,
    out_dir: Path,
    opset: int,
    skip_smoke: bool,
    out_model_name: str = "",
    out_vocab_name: str = "",
    trust_remote_code: bool = False,
    npu_qdq: bool = False,
    seq_len: int = 64,
    quant_preset: str = "u16s8",
    calib_file: Path | None = None,
    mask_fill: float = -50.0,
) -> None:
    try:
        import inspect
        import numpy as np
        import onnx
        import onnxruntime as ort
        from onnxruntime.quantization import (
            CalibrationDataReader,
            CalibrationMethod,
            QuantFormat,
            QuantType,
            quantize_dynamic,
            quantize_static,
        )
        from onnxruntime.quantization.shape_inference import quant_pre_process
        import torch
        from transformers import AutoModelForMaskedLM, AutoTokenizer
    except ImportError as exc:
        safe_print(
            f"Missing dependency: {exc}\n"
            "Install required packages first:\n"
            "  pip install torch transformers onnx onnxruntime sentencepiece safetensors numpy",
            file=sys.stderr,
        )
        sys.exit(2)

    is_qideberta = "qideberta" in model_id.lower()
    if is_qideberta:
        trust_remote_code = True
    if out_model_name:
        model_name = out_model_name
    elif npu_qdq:
        model_name = QIDEBERTA_NPU_MODEL_FILE_NAME if is_qideberta else NPU_MODEL_FILE_NAME
    else:
        model_name = QIDEBERTA_MODEL_FILE_NAME if is_qideberta else MODEL_FILE_NAME
    vocab_name = out_vocab_name or (QIDEBERTA_VOCAB_FILE_NAME if is_qideberta else VOCAB_FILE_NAME)

    out_dir.mkdir(parents=True, exist_ok=True)
    final_onnx = out_dir / model_name
    final_vocab = out_dir / vocab_name

    safe_print(
        f"[1/4] Loading model & tokenizer: {model_id} "
        f"(trust_remote_code={trust_remote_code}, npu_qdq={npu_qdq})"
    )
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

    load_kwargs: dict = {"trust_remote_code": trust_remote_code}
    if npu_qdq:
        if is_qideberta:
            safe_print(
                "      Note: skipping attn_implementation='eager' for QiDeBERTa custom modeling; "
                "post-export mask-fill clamping will apply."
            )
        else:
            load_kwargs["attn_implementation"] = "eager"
    try:
        model = AutoModelForMaskedLM.from_pretrained(model_id, **load_kwargs)
        if "attn_implementation" in load_kwargs:
            safe_print("      Applied attn_implementation='eager'")
    except TypeError:
        if "attn_implementation" in load_kwargs:
            safe_print(
                "      Note: checkpoint rejected attn_implementation='eager'; "
                "falling back to default attention implementation."
            )
            load_kwargs.pop("attn_implementation", None)
        model = AutoModelForMaskedLM.from_pretrained(model_id, **load_kwargs)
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

    class CleanBertNpuWrapper(torch.nn.Module):
        """Static-shape BERT MLM wrapper with safe finite additive attention mask (e.g. -50.0).

        Avoids transformers>=5.x -3.4e38 masking_utils / aten::index chains so all 12 encoder
        layers + LM head fuse into a single NPU EPContext subgraph under VitisAI/QNN/OpenVINO.
        """

        def __init__(self, bert_mlm: torch.nn.Module, fill_val: float):
            super().__init__()
            self.bert = bert_mlm.bert
            self.cls = bert_mlm.cls
            self.fill_val = float(fill_val)

        def forward(self, input_ids, attention_mask, token_type_ids):
            emb = self.bert.embeddings(input_ids=input_ids, token_type_ids=token_type_ids)
            ext_mask = (1.0 - attention_mask.to(torch.float32)) * self.fill_val
            ext_mask = ext_mask.unsqueeze(1).unsqueeze(2)
            hidden = emb
            for layer in self.bert.encoder.layer:
                out = layer(hidden, attention_mask=ext_mask)
                hidden = out[0] if isinstance(out, tuple) else out
            return self.cls(hidden)

    if npu_qdq and use_token_type_ids and hasattr(model, "bert") and hasattr(model, "cls"):
        wrapper = CleanBertNpuWrapper(model, mask_fill)
    else:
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
        with atomic_file_output(final_vocab) as tmp_vocab:
            if saved_vocab.is_file():
                shutil.copy2(saved_vocab, tmp_vocab)
            else:
                dump_vocab_txt(tokenizer, tmp_vocab)
            if not is_valid_vocab_file(tmp_vocab):
                raise RuntimeError(f"Exported {final_vocab.name} failed validation")

        fp32_onnx = tmp_dir / "model_fp32.onnx"
        sample_text = "我的电脑花了。"

        export_opset = max(opset, 18) if npu_qdq else opset
        if npu_qdq and export_opset != opset:
            safe_print(
                f"      Note: raising initial export opset from {opset} to {export_opset} "
                "for --npu-qdq (avoids opset-18 ReduceMean/Split schema mismatch)."
            )

        if npu_qdq:
            padded_np, _ = encode_static_padded(tokenizer, sample_text, seq_len, use_token_type_ids)
            input_ids = torch.from_numpy(padded_np["input_ids"])
            attention_mask = torch.from_numpy(padded_np["attention_mask"])
            if use_token_type_ids:
                token_type_ids = torch.from_numpy(padded_np["token_type_ids"])
                export_args = (input_ids, attention_mask, token_type_ids)
                input_names = ["input_ids", "attention_mask", "token_type_ids"]
            else:
                export_args = (input_ids, attention_mask)
                input_names = ["input_ids", "attention_mask"]
            dynamic_axes = None
        else:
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

        shape_desc = f"static [1, {seq_len}]" if npu_qdq else "dynamic [B, L]"
        safe_print(
            f"[2/4] Exporting FP32 ONNX ({shape_desc}, opset {export_opset}, inputs={input_names}) -> {fp32_onnx}"
        )
        export_kwargs = dict(
            input_names=input_names,
            output_names=["logits"],
            opset_version=export_opset,
            do_constant_folding=True,
        )
        if dynamic_axes is not None:
            export_kwargs["dynamic_axes"] = dynamic_axes
        # Prefer legacy TorchScript exporter on PyTorch 2.5+ for reliable BERT/DeBERTa graphs
        if "dynamo" in inspect.signature(torch.onnx.export).parameters:
            export_kwargs["dynamo"] = False
        with torch.no_grad():
            torch.onnx.export(wrapper, export_args, str(fp32_onnx), **export_kwargs)

        if npu_qdq:
            m_fp32 = onnx.load(str(fp32_onnx))
            n_clamped = clamp_attention_mask_fill(m_fp32, mask_fill)
            n_gelu = replace_decomposed_gelu_with_opset20_gelu(m_fp32)
            if n_clamped > 0:
                safe_print(
                    f"      Clamped {n_clamped} extreme negative attention-mask constant(s) to {mask_fill}"
                )
            if n_gelu > 0:
                safe_print(f"      Fused {n_gelu} decomposed GELU blocks into native opset-20 Gelu")
            if n_clamped > 0 or n_gelu > 0:
                onnx.save(m_fp32, str(fp32_onnx))

            prep_onnx = tmp_dir / "model_prep.onnx"
            quant_pre_process(str(fp32_onnx), str(prep_onnx), skip_symbolic_shape=False, skip_optimization=False)
            mp = onnx.load(str(prep_onnx), load_external_data=False)
            n_renamed = ensure_unique_node_names(mp)
            if n_renamed > 0:
                onnx.save(mp, str(prep_onnx))

            # Exclude integer input / embedding index ops & pure attention_mask prep chains,
            # while leaving all transformer MatMul/Gemm/LayerNorm/Gelu/Softmax/Add ops quantized so
            # AMD VitisAI (and OpenVINO/QNN) fuse the entire encoder + LM head into 1 NPU subgraph.
            excl = collect_npu_qdq_excluded_nodes(mp)

            calib_sentences = load_calibration_sentences(calib_file)
            calib_samples = [
                encode_static_padded(tokenizer, s, seq_len, use_token_type_ids)[0]
                for s in calib_sentences
            ]

            class _ListCalibReader(CalibrationDataReader):
                def __init__(self, items):
                    self._iter = iter(items)

                def get_next(self):
                    return next(self._iter, None)

            preset = quant_preset.lower()
            if preset == "u16s8":
                act_type, wt_type = QuantType.QUInt16, QuantType.QInt8
            elif preset == "u8s8":
                act_type, wt_type = QuantType.QUInt8, QuantType.QInt8
            elif preset == "s8s8":
                act_type, wt_type = QuantType.QInt8, QuantType.QInt8
            else:
                raise ValueError(f"Unsupported --quant-preset '{quant_preset}' (expected u16s8|u8s8|s8s8)")

            safe_print(
                f"[3/4] Running Static-QDQ quantization ({preset}, per_channel=True, "
                f"calib_N={len(calib_samples)}, excluded={len(excl)}) -> {final_onnx}"
            )
            with atomic_file_output(final_onnx) as tmp_out:
                quantize_static(
                    model_input=str(prep_onnx),
                    model_output=str(tmp_out),
                    calibration_data_reader=_ListCalibReader(calib_samples),
                    quant_format=QuantFormat.QDQ,
                    activation_type=act_type,
                    weight_type=wt_type,
                    per_channel=True,
                    reduce_range=False,
                    nodes_to_exclude=excl,
                    calibrate_method=CalibrationMethod.MinMax,
                    extra_options={
                        "ActivationSymmetric": (act_type == QuantType.QInt8),
                        "WeightSymmetric": True,
                        "MatMulConstBOnly": False,
                    },
                )
                stats = verify_static_qdq_onnx(tmp_out, seq_len)
                size = tmp_out.stat().st_size
                with tmp_out.open("rb") as f:
                    header = f.read(ONNX_HEADER_BYTES)
                if not is_valid_onnx_header(header, size, min_bytes=1024 * 1024):
                    raise RuntimeError("Quantized ONNX failed ModelProto header verification")
            safe_print(f"      Static-QDQ verified: {stats}")
        else:
            safe_print(f"[3/4] Running dynamic UINT8 quantization -> {final_onnx}")
            with atomic_file_output(final_onnx) as tmp_out:
                quantize_dynamic(
                    model_input=str(fp32_onnx),
                    model_output=str(tmp_out),
                    weight_type=QuantType.QUInt8,
                )
                size = tmp_out.stat().st_size
                with tmp_out.open("rb") as f:
                    header = f.read(ONNX_HEADER_BYTES)
                if not is_valid_onnx_header(header, size, min_bytes=1024 * 1024):
                    raise RuntimeError("Quantized ONNX failed ModelProto header verification")

    size = final_onnx.stat().st_size
    if not skip_smoke:
        safe_print("[4/4] Running ONNX Runtime smoke test...")
        sess = ort.InferenceSession(str(final_onnx), providers=["CPUExecutionProvider"])
        input_names_ort = {i.name for i in sess.get_inputs()}
        for sentence in ["今天天汽真好，我们去公园玩吧。", "我想买一台新电恼。", "今天新情很好。", "明天早上起穿。"]:
            if npu_qdq:
                feeds_all, actual_len = encode_static_padded(tokenizer, sentence, seq_len, use_token_type_ids)
                feeds = {k: v for k, v in feeds_all.items() if k in input_names_ort}
                logits = sess.run(None, feeds)[0][0, :actual_len, :]
            else:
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
            pred_text = "".join(tokenizer.convert_ids_to_tokens(pred_ids)).replace("▁", "").replace("##", "")
            safe_print(f"  {sentence} -> {pred_text}")

    safe_print("\nArtifacts ready:")
    safe_print(
        f"  {final_onnx}  ({size / (1024 * 1024):.1f} MB, sha256={sha256_file(final_onnx)})"
    )
    vocab_size = final_vocab.stat().st_size
    safe_print(
        f"  {final_vocab} ({vocab_size / 1024:.1f} KB, sha256={sha256_file(final_vocab)})"
    )


def main() -> None:
    _configure_console_stdio()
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
        help="Initial ONNX export opset version (default: 17; raised to >=18 for --npu-qdq and converted to 20 when Gelu fusion applies)",
    )
    parser.add_argument(
        "--npu-qdq",
        action="store_true",
        help="Export static-shape [1, --seq-len] Static-QDQ ONNX model for desktop NPUs (AMD VitisAI / Intel OpenVINO / Qualcomm QNN)",
    )
    parser.add_argument(
        "--seq-len",
        type=int,
        default=64,
        choices=[32, 64, 128],
        help="Fixed sequence length when --npu-qdq is enabled (default: 64)",
    )
    parser.add_argument(
        "--quant-preset",
        default="u16s8",
        choices=["u16s8", "u8s8", "s8s8"],
        help="Static-QDQ activation/weight quantization preset for --npu-qdq (default: u16s8 — A16W8 recommended for AMD XDNA 2)",
    )
    parser.add_argument(
        "--calib-file",
        type=Path,
        default=None,
        help="Optional UTF-8 newline-delimited Chinese calibration sentences file for --npu-qdq",
    )
    parser.add_argument(
        "--mask-fill",
        type=float,
        default=-50.0,
        help="Finite additive attention mask value for NPU QDQ fusion (default: -50.0)",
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
        npu_qdq=args.npu_qdq,
        seq_len=args.seq_len,
        quant_preset=args.quant_preset,
        calib_file=args.calib_file,
        mask_fill=args.mask_fill,
    )


if __name__ == "__main__":
    main()
