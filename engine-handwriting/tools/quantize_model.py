#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把 fp32 的手写模型动态量化成 int8，产出的就是随包的那份 `ochwpro.onnx`。

用法：
    python engine-handwriting/tools/quantize_model.py <fp32.onnx> <输出.onnx>

随包用的是 CyIME 微调过的 v1.2（底模 MIT，微调权重同样按 MIT 分发）：
    https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/ochwpro-v1.2-ochwpro.onnx
sha256 8a6095f9ccd222fa391d4e98e2795f478d3d88daaa62d4844677fac18c7acb02，7,001,270 字节。

上游底模（MIT，未微调）：
    https://www.modelscope.cn/models/bikeand/ochwpro/resolve/master/ochwpro.onnx
sha256 eb04d62a314c7d7bac4e34d6ce0c24137474d30ff94b929115a621385420ce13，7,001,270 字节。
"""
import pathlib
import sys

from onnxruntime.quantization import QuantType, quantize_dynamic


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__, file=sys.stderr)
        return 1
    source = pathlib.Path(sys.argv[1])
    target = pathlib.Path(sys.argv[2])
    if not source.is_file():
        print(f"找不到模型：{source}", file=sys.stderr)
        return 1
    quantize_dynamic(str(source), str(target), weight_type=QuantType.QInt8)
    print(f"{target}：{target.stat().st_size} 字节")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
