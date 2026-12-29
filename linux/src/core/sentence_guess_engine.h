// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 「猜你想打」桌面端推理引擎与后台异步防抖工作线程（Windows / macOS / Linux 共用）。
#ifndef ZG_CORE_SENTENCE_GUESS_ENGINE_H_
#define ZG_CORE_SENTENCE_GUESS_ENGINE_H_

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <unordered_map>

#include "core/guess_model.h"
#include "core/sentence_guess_scorer.h"

namespace zg {

/**
 * 同步端侧 ONNX 推理后端（单线程内使用，支持运行时动态加载 ONNX Runtime 共享库）。
 *
 * 构建环境不含 `onnxruntime_c_api.h` 或用户机器未装共享库时静默降级为不可用，绝不崩溃。
 */
class OnnxSentenceGuessRunner {
 public:
  OnnxSentenceGuessRunner();
  ~OnnxSentenceGuessRunner();

  OnnxSentenceGuessRunner(const OnnxSentenceGuessRunner &) = delete;
  OnnxSentenceGuessRunner &operator=(const OnnxSentenceGuessRunner &) = delete;

  /** 本二进制是否在编译期启用了 ONNX Runtime C API 支持。 */
  static bool compiledWithOrt();

  /** 指定自定义模型目录（默认使用 `guessModelsDir()`，单元测试可覆盖）。 */
  void setModelsDir(const std::string &dir);

  /** 设置推理加速后端（cpu / auto / npu / vitisai / openvino / qnn 等）；变更时会在下次加载生效。 */
  void setProvider(const std::string &provider);
  std::string activeProvider() const;
  std::string providerFallbackReason() const;

  // 由 preparePipeline 预热，普通候选和智能预测共用只读重排会话。
  static bool loadBundledReranker(const std::string &sharedDir);
  static bool isBundledRerankerLoaded();
  static void unloadBundledReranker();
  static bool isTextInRerankerVocab(const std::string &text);
  static void clearRerankerKvCache();
  static void setRerankerKvCacheEnabled(bool enabled);
  /** 预热左上下文 KV-Cache（可选在上屏后异步/空闲时调用，降低下次击键延迟）。 */
  static void warmRerankerContext(const std::string &context);
  static std::vector<float> rankOrdinaryCandidates(
      const std::string &context,
      const std::vector<std::string> &words,
      int64_t *latencyUsOut = nullptr,
      bool *cacheHitOut = nullptr,
      const std::string &rightContext = {});
  static std::vector<float> rankCandidates(const std::string &context,
                                           const std::vector<std::string> &words,
                                           const std::string &rightContext = {});
  /**
   * 使用随包因果语言模型（lm_step.ort）对语音定稿同音纠错候选整句批量打分。
   * 不污染打字候选栏的线程本地缓存；若重排器未加载或含词表外字符则返回空。
   */
  static std::vector<float> scoreVoiceClauses(
      const std::string &context,
      const std::vector<std::string> &clauses);

  /** 按需加载模型与词表；文件未变时复用已有会话。 */
  bool ensureLoaded();

  /** 立即释放 ONNX 会话与词表（解除文件句柄占用，便于删除或重下模型）。 */
  void unload();

  bool isLoaded() const;

  /** 执行一次同步语义纠错 + 按键距离联合打分；无更优结果返回空串。 */
  std::string run(const SentenceGuessRequest &request);

  /**
   * 静态序列长度模型（如 NPU `[1, 64]`）适配：当 `encoded.inputIds.size() > staticSeqLen` 时，
   * 直接从 `[CLS]` 后裁掉溢出数量的上文 token 并同步前移 `candidateOffset`。
   * 若裁掉全部上文后仍超出 `staticSeqLen`，返回 false。
   */
  static bool trimEncodedInputForStaticSeq(EncodedGuessInput &encoded,
                                           size_t staticSeqLen);

 private:
  struct Impl;
  static Impl &bundledReranker();
  std::unique_ptr<Impl> impl_;
};

/**
 * 异步防抖「猜你想打」工作线程：
 *
 * 主线程（输入法 UI / 键事件线程）调用 `schedule()` 非阻塞投递请求，
 * 工作线程在停顿 `debounceMs` 后运行推理，结果写回会话槽并回调 `onReady` 通知界面刷新。
 */
class SentenceGuessWorker {
 public:
  using ReadyCallback =
      std::function<void(uint64_t sessionId, uint64_t generation)>;
  using CustomInferFn =
      std::function<std::string(const SentenceGuessRequest &)>;

  SentenceGuessWorker();
  ~SentenceGuessWorker();

  SentenceGuessWorker(const SentenceGuessWorker &) = delete;
  SentenceGuessWorker &operator=(const SentenceGuessWorker &) = delete;

  /** 设置推理完成时的轻量通知回调（从工作线程触发，实现须线程安全且非阻塞）。 */
  void setReadyCallback(ReadyCallback cb);

  /** 注入自定义推理函数（单元测试用；置空恢复默认 ONNX Runner）。 */
  void setCustomInferForTest(CustomInferFn fn);

  /** 设置整句猜想模型的推理加速后端（线程安全，变更后触发后台重载）。 */
  void setProvider(const std::string &provider);

  /** 投递一次防抖猜测请求；同一会话的新请求会自动取代旧的未执行任务。 */
  void schedule(uint64_t sessionId, uint64_t generation,
                SentenceGuessRequest request,
                int debounceMs = kGuessDebounceMs);

  /** 取消某会话挂起或已就绪的猜测结果。 */
  void cancel(uint64_t sessionId);

  /** 取消全部会话并让工作线程卸载模型（关闭开关或模型版本号变更时调用）。 */
  void requestUnload();

  /** 非阻塞取回某会话指定代次的结果；若未就绪或代次已过期返回 std::nullopt。 */
  std::optional<std::string> takeReady(uint64_t sessionId,
                                       uint64_t expectedGeneration);

  /** 停止后台线程并释放资源。 */
  void shutdown();

 private:
  struct PendingTask {
    uint64_t sessionId = 0;
    uint64_t generation = 0;
    SentenceGuessRequest request;
    std::chrono::steady_clock::time_point runAt;
  };

  struct ReadyResult {
    uint64_t generation = 0;
    std::string text;
  };

  void ensureThreadStartedLocked();
  void workerLoop();

  std::mutex mutex_;
  std::condition_variable cv_;
  bool threadStarted_ = false;
  bool stopping_ = false;
  bool unloadRequested_ = false;
  bool providerDirty_ = false;
  std::string requestedProvider_ = "cpu";
  std::optional<PendingTask> pending_;
  std::unordered_map<uint64_t, uint64_t> latestGen_;
  std::unordered_map<uint64_t, ReadyResult> ready_;
  ReadyCallback readyCb_;
  CustomInferFn customInfer_;
  OnnxSentenceGuessRunner runner_;
  std::thread worker_;
};

}  // namespace zg

#endif  // ZG_CORE_SENTENCE_GUESS_ENGINE_H_
