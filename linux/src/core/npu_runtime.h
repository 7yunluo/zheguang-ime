// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端 NPU / ONNX Runtime Plugin EP v2 运行时发现、模型兼容性检查、隔离预编译缓存与探针。
// 纯动态发现（不捆绑任何专有微软/厂商 EP DLL），非 Windows 平台安全降级为 CPU。
#ifndef ZG_CORE_NPU_RUNTIME_H_
#define ZG_CORE_NPU_RUNTIME_H_

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <utility>
#include <vector>

// Forward declarations so callers (e.g. desktop-speech) do not need onnxruntime_c_api.h.
struct OrtApi;
struct OrtEnv;
struct OrtSessionOptions;

namespace zg::npu {

/** 用户可选 EP 插件目录（Windows: %LOCALAPPDATA%\ZheGuang\runtime\ep，其他平台: <home>/runtime/ep）。 */
std::string userEpDir();

/** WindowsApps 路径零拷贝目录联接根目录（%LOCALAPPDATA%\ZheGuang\runtime\ep_links）。 */
std::string epLinksDir();

/** NPU 编译产物与验证清单缓存目录（Windows: %LOCALAPPDATA%\ZheGuang\cache\npu）。 */
std::string npuCacheDir();

/** 单条已发现或系统注册的 ONNX Runtime Execution Provider 插件信息。 */
struct EpPluginInfo {
  std::string id;                   // "vitisai" | "openvino" | "qnn" | "directml" | "amdgpu" | "migraphx" | "webgpu" | "tensorrt_rtx" | "cpu"
  std::string epName;               // e.g. "VitisAIExecutionProvider", "OpenVINOExecutionProvider", "QNNExecutionProvider"
  std::string deviceType;           // "npu" | "gpu" | "cpu"
  std::string vendor;               // "AMD" | "Intel" | "Qualcomm" | "NVIDIA" | "Microsoft"
  std::string source;               // "user_dir" | "winml_catalog" | "appx_workload" | "builtin"
  std::string version;              // 插件/包版本
  std::string libraryPath;          // 原始 DLL 路径（若在 WindowsApps 下可能触发 Peano VFS 限制）
  std::string resolvedLibraryPath;  // 经目录联接解析后的安全无空格路径（供 RegisterExecutionProviderLibrary 使用）
  bool certified = false;
  bool available = false;           // 本机 DLL 实际存在且可加载
};

/** 发现本机所有可用/已注册的 EP 插件（优先级: WinML Catalog > Appx Workload > userEpDir）。 */
std::vector<EpPluginInfo> discoverEpPlugins();

/** 按来源优先级（WinML > Appx > user_dir）与版本号对原始发现列表去重，不跨来源传播 certified 标记。 */
std::vector<EpPluginInfo> mergeDiscoveredEpPlugins(std::vector<EpPluginInfo> raw);

/** 校验候选路径经规范化后是否严格位于 rootDir 内部（拒绝 `..` 穿越与兄弟前缀绕过）。 */
bool isPathStrictlyContainedIn(const std::string &candidatePath,
                               const std::string &rootDir);

/** 按用户期望的 provider 名称（auto/npu/vitisai/openvino/qnn/directml 等）选出最佳可用插件。 */
std::optional<EpPluginInfo> selectEpPlugin(
    const std::string &requestedProvider,
    const std::vector<EpPluginInfo> &plugins = {});

/**
 * 若 EP DLL 位于受限的 C:\Program Files\WindowsApps\ 下，在 epLinksDir() 下创建零拷贝目录联接
 * 以规避 AMD Peano VFS 路径解析失败；联接失败或非 WindowsApps 路径时原样回退。
 */
std::string ensureSafeEpLibraryPath(const EpPluginInfo &ep);

/** 读取本机 NPU 硬件名称与驱动版本（Windows: PnP/注册表/DXCore；其他平台返回空）。 */
struct HardwareNpuInfo {
  bool detected = false;
  std::string name;
  std::string driverVersion;
  std::string vendor;
};
HardwareNpuInfo detectHardwareNpu();

/** 轻量 ONNX/ORT 模型格式与量化类型判定（纯 wire-format 扫描，无外部 protobuf 依赖）。 */
enum class ModelFormat {
  Unknown = 0,
  OrtCpuFused,
  OnnxStaticQdq,
  OnnxDynamicInt8,
  OnnxFloat,
  OnnxPreCompiledContext,
};

std::string modelFormatToString(ModelFormat format);

struct ModelInputInfo {
  std::string name;
  int32_t elemType = 0;         // ONNX TensorProto DataType (1=FLOAT, 6=INT32, 7=INT64, 9=BOOL, 10=FLOAT16)
  std::vector<int64_t> dims;    // >0 表示静态维度，-1 表示动态/符号维度
};

struct ModelInspection {
  bool valid = false;
  ModelFormat format = ModelFormat::Unknown;
  bool npuCompatible = false;
  bool hasDynamicInputShapes = false;
  uint64_t fileSize = 0;
  int64_t irVersion = 0;
  int64_t opsetVersion = 0;
  size_t totalNodes = 0;
  size_t dynamicQuantNodes = 0;  // DynamicQuantizeLinear / MatMulInteger / DynamicQuantizeMatMul
  size_t qdqNodes = 0;           // QuantizeLinear / DequantizeLinear
  size_t epContextNodes = 0;     // EPContext
  std::vector<ModelInputInfo> inputs;
  std::string reason;            // "ok" | "ort_cpu_fused" | "model_dynamic_int8" | "dynamic_shapes" | "invalid_file" | "missing_file"
};

ModelInspection inspectOnnxModelForNpu(const std::string &modelPath);

/** 隔离预编译缓存清单状态。 */
enum class CacheStatus {
  Missing = 0,
  Ready,
  Failed,
  SlowerThanCpu,
};

std::string cacheStatusToString(CacheStatus status);

struct CacheManifest {
  CacheStatus status = CacheStatus::Missing;
  std::string cacheKey;
  std::string epName;
  std::string epVersion;
  std::string driverVersion;
  std::string sourceModel;
  std::string contextModel;
  double cpuMs = 0.0;
  double npuMs = 0.0;
  double compileMs = 0.0;
  double maxAbsDiff = 0.0;
  double cosineSimilarity = 0.0;
  std::string reason;
};

/** 预编译精度校验指标（检查非有限值、尺寸一致、最大绝对误差与余弦相似度）。 */
struct OutputAccuracyMetrics {
  bool passed = false;
  bool allFinite = true;
  bool sizeMatched = true;
  double maxAbsDiff = 0.0;
  double cosineSimilarity = 0.0;
  std::string reason;
};

OutputAccuracyMetrics evaluateOutputAccuracy(const std::vector<float> &cpuOut,
                                             const std::vector<float> &npuOut);

/** 按 Win32 `CommandLineToArgvW` 规则精确转义单个命令行参数（处理空格、内嵌引号与尾部反斜杠）。 */
std::string quoteWin32CommandLineArg(const std::string &arg);

std::string computeModelCacheKey(const std::string &modelPath,
                                 const EpPluginInfo &ep,
                                 const std::string &driverVersion);
std::string cacheManifestPath(const std::string &cacheDir,
                              const std::string &cacheKey);
std::string cacheContextModelPath(const std::string &cacheDir,
                                  const std::string &cacheKey);
CacheManifest readCacheManifest(const std::string &cacheDir,
                                const std::string &cacheKey);
bool writeCacheManifest(const std::string &cacheDir,
                        const CacheManifest &manifest);
bool clearNpuCache(const std::string &cacheDir = {});

/** 查找与当前可执行文件同目录或安装目录下的 zheguang-cli.exe。 */
std::string findZheGuangCliPath();

/**
 * 异步启动隔离的 `zheguang-cli npu-compile` 子进程（CWD 锁定在 cacheDir，防止 VitisAI 污染工作目录
 * 及 glog FATAL 拖垮主进程）。按 cacheKey + 存活句柄去重，允许清缓存/更新模型后重新编译并限制异常崩溃重试。
 */
bool launchAsyncCompileWorker(const std::string &modelPath,
                              const std::string &epId,
                              const std::string &cacheDir = {},
                              const std::string &cacheKey = {});

/** 检查指定 cacheDir/cacheKey 对应的后台编译子进程是否仍在运行。 */
bool isAsyncCompileRunning(const std::string &cacheDir,
                           const std::string &cacheKey);

/** 供 zheguang-cli / 离线测试调用：在当前进程内执行编译 -> 写入 ep.context -> 验证精度与耗时 -> 写清单。 */
struct CompileResult {
  bool ok = false;
  CacheManifest manifest;
  std::string error;
};
CompileResult compileModelToEpContext(const std::string &modelPath,
                                      const std::string &requestedEp = "auto",
                                      const std::string &cacheDir = {},
                                      bool skipBench = false);

/** 供 zheguang-cli npu-bench / 性能验收调用。 */
struct BenchResult {
  bool ok = false;
  std::string epUsed;
  double createMs = 0.0;
  double firstRunMs = 0.0;
  double medianMs = 0.0;
  double p95Ms = 0.0;
  double minMs = 0.0;
  std::string error;
};
BenchResult benchmarkModel(const std::string &modelPath,
                           const std::string &requestedEp = "cpu",
                           int iters = 20,
                           int warmup = 5,
                           const std::string &cacheDir = {});

/** ORT Plugin EP v2 会话挂载辅助（要求 ORT API >= 22，严禁开启 VitisAI profiling）。 */
struct EpSessionAttachment {
  bool attached = false;
  std::string epName;
  std::string registrationName;
  std::string error;
};

EpSessionAttachment attachPluginEpToSessionOptions(
    const OrtApi *api,
    uint32_t ortApiVersion,
    OrtEnv *env,
    OrtSessionOptions *opts,
    const EpPluginInfo &ep,
    const std::vector<std::pair<std::string, std::string>> &epOptions = {});

void unregisterPluginEpIfNeeded(const OrtApi *api,
                                uint32_t ortApiVersion,
                                OrtEnv *env,
                                const std::string &registrationName);

/**
 * 为已打补丁的 sherpa-onnx Plugin EP v2 生成 UTF-8 `key=value` 配置文件，返回文件路径。
 * 生成的键：ep_name, ep_library_path, device_type, ep_context_enable, ep_context_file_path,
 * cache_dir 以及可选的 opt.<k>=<v>。失败返回空串。
 */
std::string writeSherpaPluginEpConfig(
    const EpPluginInfo &ep,
    const std::string &cacheDir = {},
    const std::string &contextModelPath = {},
    bool enableContext = false,
    const std::vector<std::pair<std::string, std::string>> &extraOptions = {});

/** 单个模型槽位（reranker / guess / speech）的加速探针摘要。 */
struct ModelProbeEntry {
  std::string modelName;
  std::string modelPath;
  std::string format;           // "ort_cpu_fused" | "dynamic_int8" | "static_qdq" | "float" | "ep_context" | "missing"
  bool installed = false;
  bool npuCompatible = false;
  std::string configuredProvider;
  std::string activeProvider;   // "cpu" | "vitisai" | "openvino" | "qnn" | ...
  std::string cacheStatus;      // "missing" | "ready" | "failed" | "slower_than_cpu" | "not_applicable"
  std::string reason;           // e.g. "ort_cpu_fused_pinned_cpu" | "model_dynamic_int8" | "npu_ready" | "npu_not_detected"
  double cpuMs = 0.0;
  double npuMs = 0.0;
  bool hasSherpaPluginEpV2 = false;
  bool sherpaPluginEpV2 = false;
};

/** 桌面端完整加速器与模型状态探针结果（对应 `zheguang-cli npu-probe --json` 输出）。 */
struct DesktopAcceleratorProbe {
  int schemaVersion = 1;
  std::string platform;
  std::string ortVersion;
  uint32_t ortApiVersion = 0;
  bool npuDetected = false;
  std::string npuName;
  std::string driverVersion;
  std::string epUserDir;
  std::string cacheDir;
  std::vector<EpPluginInfo> providers;
  ModelProbeEntry reranker;
  ModelProbeEntry guess;
  ModelProbeEntry speech;
};

DesktopAcceleratorProbe probeDesktopAccelerators();
std::string desktopAcceleratorProbeToJson(const DesktopAcceleratorProbe &probe);

}  // namespace zg::npu

#endif  // ZG_CORE_NPU_RUNTIME_H_
