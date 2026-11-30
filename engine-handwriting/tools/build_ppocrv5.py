#!/usr/bin/env python3
"""将官方 PP-OCRv5_mobile_rec (ONNX) 清理无用节点、升级至 opset 11 并动态量化为 INT8。

用法：
    python3 engine-handwriting/tools/build_ppocrv5.py <inference.onnx> <inference.yml> <输出目录>

上游模型来源（Apache-2.0）：
    https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx
    - inference.onnx (16,534,782 B, sha256 da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092)
    - inference.yml  (148,345 B, 内含 18,383 字符字典 PostProcess.character_dict)
"""
from __future__ import annotations

import pathlib
import sys
import tempfile

import onnx
from onnx import TensorProto, helper
from onnxruntime.quantization import QuantType, quantize_dynamic


def extract_dict(yml_path: pathlib.Path, out_dict: pathlib.Path) -> int:
    lines = yml_path.read_text(encoding="utf-8").splitlines()
    start = lines.index("  character_dict:") + 1
    chars: list[str] = []
    for line in lines[start:]:
        if line.startswith("  - "):
            chars.append(line[4:])
        else:
            break
    chars.append(" ")
    out_dict.write_text("\n".join(chars) + "\n", encoding="utf-8")
    return len(chars)


def upgrade_and_quantize(src_onnx: pathlib.Path, out_onnx: pathlib.Path) -> None:
    model = onnx.load(str(src_onnx))
    used = {inp for node in model.graph.node for inp in node.input if inp} | {
        o.name for o in model.graph.output
    }
    new_nodes = []
    for idx, node in enumerate(model.graph.node):
        if node.op_type == "Constant":
            if not any(o in used for o in node.output):
                continue
            if len(node.attribute) == 1 and node.attribute[0].name == "value":
                tensor = node.attribute[0].t
                if tensor.data_type == TensorProto.FLOAT and len(tensor.raw_data) >= 1024:
                    tensor.name = node.output[0]
                    model.graph.initializer.append(tensor)
                    continue
        elif node.op_type == "BatchNormalization":
            for i in range(len(node.attribute) - 1, -1, -1):
                if node.attribute[i].name == "spatial":
                    del node.attribute[i]
        elif node.op_type == "Slice" and len(node.input) == 1:
            attrs = {a.name: list(a.ints) for a in node.attribute}
            del node.attribute[:]
            for key in ("starts", "ends", "axes"):
                if key in attrs:
                    iname = f"{node.name}_{idx}_{key}"
                    model.graph.initializer.append(
                        helper.make_tensor(iname, TensorProto.INT64, [len(attrs[key])], attrs[key])
                    )
                    node.input.append(iname)
        new_nodes.append(node)
    del model.graph.node[:]
    model.graph.node.extend(new_nodes)

    used = {inp for node in model.graph.node for inp in node.input if inp} | {
        o.name for o in model.graph.output
    }
    kept = [init for init in model.graph.initializer if init.name in used]
    del model.graph.initializer[:]
    model.graph.initializer.extend(kept)
    kept_in = [i for i in model.graph.input if i.name in used or i.name == "x"]
    del model.graph.input[:]
    model.graph.input.extend(kept_in)

    model.opset_import[0].version = 11
    with tempfile.NamedTemporaryFile(suffix=".onnx") as tmp:
        onnx.save(model, tmp.name)
        quantize_dynamic(
            tmp.name,
            str(out_onnx),
            weight_type=QuantType.QUInt8,
            extra_options={"DefaultTensorType": TensorProto.FLOAT},
        )


def main() -> int:
    if len(sys.argv) != 4:
        print(__doc__, file=sys.stderr)
        return 1
    src_onnx = pathlib.Path(sys.argv[1])
    src_yml = pathlib.Path(sys.argv[2])
    out_dir = pathlib.Path(sys.argv[3])
    out_dir.mkdir(parents=True, exist_ok=True)
    out_onnx = out_dir / "ppocrv5_rec.onnx"
    out_dict = out_dir / "ppocrv5_dict.txt"
    upgrade_and_quantize(src_onnx, out_onnx)
    count = extract_dict(src_yml, out_dict)
    print(f"已生成 {out_onnx} ({out_onnx.stat().st_size} B) 与 {out_dict} ({count} 字符)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
