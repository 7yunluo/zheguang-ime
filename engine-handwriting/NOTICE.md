# 第三方许可声明 —— engine-handwriting

本模块随包分发的手写识别模型与推理运行时都不是晢珖自己的产物，各自的许可与出处如下。

## ochwpro 手写识别模型

- 文件：`src/main/assets/handwriting/ochwpro.onnx`（2,231,362 B，fp32 微调版的 int8 动态量化版）、
  `src/main/assets/handwriting/char_index.json`（51,317 B）
- 底模：https://github.com/ximeiorg/ochwpro （commit `54c326d3`），MIT License，Copyright (c) 2026 ochwpro
  上游 fp32 原版 sha256 `eb04d62a314c7d7bac4e34d6ce0c24137474d30ff94b929115a621385420ce13`（7,001,270 B）
- 微调版：CyIME 在底模上用用户贡献的手写样本微调了输出层，公开在其 ModelScope 仓库
  `Cyletix/cyime-model`（https://www.modelscope.cn/models/Cyletix/cyime-model），
  本项目用的是其中的 v1.2：sha256 `8a6095f9ccd222fa391d4e98e2795f478d3d88daaa62d4844677fac18c7acb02`（7,001,270 B）
- 本项目随包的 int8 版：sha256 `c3a9541bf33c79e58254709902692e10023438280de40214bd1e5ef630394105`
- 量化：用 `engine-handwriting/tools/quantize_model.py`（onnxruntime 的 `quantize_dynamic`，QInt8 权重）
  从 v1.2 直接量化，未做训练或改图
- 许可：底模 MIT；CyIME 把微调后的权重按同一许可分发（其 README 的模型表写明 ochwpro MIT），
  再分发须保留上面的版权声明
- 说明：模型为单字分类器，共 7,356 类，字表口径来自 CASIA 手写单字库（CASIA-OLHWDB）的常用字集合，过滤非汉字类后为 7,185 个汉字。训练语料的授权需自行向原始数据方确认，本项目只转述出处、不代做授权。

MIT License 全文：

```
MIT License

Copyright (c) 2026 ochwpro

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## PP-OCRv5_mobile_rec 手写与文本识别模型

- 文件：`src/main/assets/handwriting/ppocrv5_rec.onnx`（4,352,645 B，fp32 原版的 QUInt8 动态量化版，sha256 `02ca364a7ac1b201391526650b50a933e257065fc179b7be13fa9c6039db5ce3`）、
  `src/main/assets/handwriting/ppocrv5_dict.txt`（74,077 B，18,384 字符，其中 CJK 汉字 15,702 个）
- 来源：https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx （PaddleOCR，Apache License 2.0，Copyright (c) PaddlePaddle Contributors）
  上游 fp32 原版 `inference.onnx` sha256 `da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092`（16,534,782 B）
- 量化：用 `engine-handwriting/tools/build_ppocrv5.py` 清理无用常量、升级至 opset 11 并做 QUInt8 动态量化

## ONNX Runtime

- 依赖：`com.microsoft.onnxruntime:onnxruntime-android:1.28.0`
- 项目：https://github.com/microsoft/onnxruntime
- 许可：MIT License，Copyright (c) Microsoft Corporation
- 说明：随 AAR 分发的 `libonnxruntime.so` / `libonnxruntime4j_jni.so` 各 ABI 一套；晢珖只在 APK 里保留 `arm64-v8a`。
