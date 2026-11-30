# :engine-handwriting —— 手写识别运行时

手写识别的推理层：ONNX Runtime 跑 `ochwpro` 单字分类模型，推理放在独立的 `:inference` 进程，主进程只通过 AIDL 调用。设计依据、实测数据与坑见 `docs/handwriting-research.md`。

## 结构

| 文件 | 作用 |
|---|---|
| `src/main/aidl/.../IHandwritingService.aidl` | 主进程 → 推理进程的接口：`loadModel` / `isModelLoaded` / `unloadModel` / `recognize` |
| `HandwritingService.kt` | `:inference` 进程里的 Service，模型没加载时 `recognize` 返回空数组 |
| `HandwritingInference.kt` | 加载会话、预处理笔迹、跑推理、softmax 取 topK 汉字；资产拷到 `filesDir/handwriting/` |
| `HandwritingEngine.kt` | 主进程侧的 `object`，实现 `:engine` 的 `HandwritingRecognizer`，负责绑定、重连、超时与降级 |

## 模型

- `src/main/assets/handwriting/ochwpro.onnx`，出处与许可见 `NOTICE.md`（MIT）。7,356 个类，`char_index.json` 的 `chars` 数组顺序就是类序号。
- 首次 `loadModel` 把资产拷到 `filesDir/handwriting/ochwpro.onnx`，同时写一个记录字节数的 `ochwpro.stamp`；下次载入时文件长度与戳一致就直接复用，不重拷。换了模型要把戳一起重新生成（改资产自然就大小对不上，会重拷）。
- 会话参数：`setCPUArenaAllocator(false)`、`setIntraOpNumThreads(2)`、`session.intra_op.allow_spinning = 0`、`session.inter_op.allow_spinning = 0`，不挂 NNAPI。

### 输入输出张量

| 名称 | 类型与形状 | 内容 |
|---|---|---|
| `input` | `float32[1, 200, 5]` | 每步 5 个特征：归一化 x、归一化 y、dx、dy、落笔标志 |
| `mask` | `bool[1, 200]` | 该步有没有笔迹 |
| `logits` | `float32[1, 7356]` | 每个类的原始分，推理侧自己 softmax |

输入输出名在运行时从 `OrtSession.inputNames` / `outputNames` 现读，名字里带 `mask` 的当掩码，另一个当数据，所以换模型不用改代码。

预处理（200 点采样、每笔 8 点 / 连笔 40 点、包围盒归一化）在 `:core` 的 `HandwritingInk`，与训练口径绑死，换模型必须一起核对。

### 换模型

1. 把新的 `.onnx` 与 `char_index.json` 放进 `src/main/assets/handwriting/`（文件名保持 `ochwpro.onnx` / `char_index.json`，`HandwritingAssets` 按这两个名字取）。
2. 张量名要么保持 `input` / `mask` / `logits`，要么保证掩码输入名字里带 `mask`，数据输入是另一条。
3. 形状变了就改 `HandwritingInk.FIXED_LEN` / `FEATURE_DIM` 与推理侧的 `shape`，并把 `HandwritingInference.open()` 里读 `chars` 的顺序核对一遍。
4. 更新 `NOTICE.md` 的出处、commit 与 sha256。
5. 跑一次 `./gradlew :engine-handwriting:assembleDebug`。

## 降级

所有失败（资产缺失、`UnsatisfiedLinkError`、`OrtException`、推理进程被杀、调用超时）都收敛成「不可用」：`HandwritingEngine.isAvailable()` 为假、`recognize()` 返回空表，异常不进输入法。设备 ABI 里没有 `arm64-v8a` 时直接判不可用（APK 里排掉了其余 ABI 的 `libonnxruntime*.so`）。
