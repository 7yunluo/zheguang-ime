// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 一键纠偏记忆表：记录「退格重选」与「跳过首选」信号，持久化至 contextual_regret.tsv（21 天半衰期）。
#ifndef ZG_CORE_CONTEXTUAL_REGRET_H_
#define ZG_CORE_CONTEXTUAL_REGRET_H_

#include <cstddef>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace zg {

class WordSet;

struct RegretEntry {
  std::string ctx2;
  std::string code;
  std::string word;
  float regret = 0.0f;
  float boost = 0.0f;
  int64_t lastSec = 0;
};

class ContextualRegret {
 public:
  static constexpr size_t kMaxEntries = 4000;
  static constexpr double kHalfLifeDays = 21.0;
  static constexpr int64_t kMaxAgeSec = 90LL * 24 * 3600;
  static constexpr float kBackspaceRegret = 2.2f;
  static constexpr float kBackspaceBoost = 2.2f;
  static constexpr float kGlobalBackspaceRegret = 1.4f;
  static constexpr float kGlobalBackspaceBoost = 1.4f;
  static constexpr float kSkipRegret = 0.10f;
  static constexpr float kSkipBoost = 0.35f;
  static constexpr float kExplicitBackspaceSwapThreshold = 1.5f;
  static constexpr float kMaxNetDelta = 6.0f;

  ContextualRegret() = default;

  static ContextualRegret &instance();

  /** 绑定并加载 TSV（格式：ctx2\tcode\tword\tregret\tboost\tlastSec）。 */
  void load(const std::string &path);

  /** 从 TSV 文本解析（自动衰减、过滤超时与明显码词错配脏条目，供 Android/JVM 与测试复用）。 */
  void parseFromText(const std::string &text, int64_t nowSec = 0,
                     const WordSet *wordSet = nullptr);

  /** 序列化为 TSV 文本（按当前时间衰减并剔除低幅条目）。 */
  std::string toText(int64_t nowSec = 0) const;

  /** 将脏数据原子落盘；force 为假时按写入次数与时间间隔节流。 */
  bool flush(bool force = true);

  /** 清空内存状态与路径（单元测试隔离用）。 */
  void reset();

  /** 仅清空内存条目（保留路径）。 */
  void clear();

  /** 删除指定词（及其简体形式）在所有上下文与编码下的全部悔恨/增益记录；有删除返回 true。 */
  bool removeWord(const std::string &word);

  /**
   * 载入轻量级单字读音兜底表（`字\t音节1,音节2`），供未常驻完整 C++ `WordSet` 的端（如 Android JNI）
   * 仍可执行 `isPlausibleCodeForWord` 脏条目拦截。
   */
  static bool loadFallbackCharReadings(std::string_view tsvData);

  /** 是否已载入单字读音兜底表。 */
  static bool hasFallbackCharReadings();

  /** 校验编码与词面是否合理匹配，拦截跨词改写产生的脏条目（如 anvl/上传、na/我、df/等我）。 */
  static bool isPlausibleCodeForWord(const std::string &code,
                                     const std::string &word,
                                     const WordSet *wordSet = nullptr);

  /** 退格重选：用户刚删除错词 `wrong` 并对同一编码 `code` 改选了 `right`。 */
  void recordBackspaceReplace(const std::string &context,
                              const std::string &code,
                              const std::string &wrong,
                              const std::string &right,
                              int64_t nowSec = 0,
                              const WordSet *wordSet = nullptr);

  /** 跳过首位：用户在编码 `code` 下跳过默认首位 `skippedTop1`，主动选了 `chosen`。 */
  void recordSkipTop1(const std::string &context,
                      const std::string &code,
                      const std::string &skippedTop1,
                      const std::string &chosen,
                      int64_t nowSec = 0,
                      const WordSet *wordSet = nullptr);

  /** 正常主动选词：清除该词残留的后悔罚分，避免永久打压。 */
  void recordIntentionalPick(const std::string &context,
                             const std::string &code,
                             const std::string &word,
                             int64_t nowSec = 0);

  /** 查询净打分增量（负值压制、正值提权，范围 [-6.0, +6.0]）。 */
  float netDelta(const std::string &context,
                 const std::string &code,
                 const std::string &word,
                 int64_t nowSec = 0) const;

  /** 批量构造候选表的非零增益映射。 */
  std::unordered_map<std::string, float> buildExtraBoosts(
      const std::string &context,
      const std::string &code,
      const std::vector<std::string> &candidates,
      int64_t nowSec = 0) const;

  /** 纯规则重排兜底（不依赖神经模型），对齐 Android ContextualRegret.rerank。 */
  std::vector<std::string> rerank(
      const std::string &context,
      const std::string &code,
      const std::vector<std::string> &candidates,
      int64_t nowSec = 0,
      const std::function<bool(const std::string &)> &eligibleForReorder = nullptr,
      const std::function<bool(const std::string &, const std::string &, double)>
          &canSwapTop1 = nullptr) const;

  size_t size() const;
  bool empty() const;

 private:
  static int64_t resolveNowSec(int64_t nowSec);
  static std::string normalizeCtx2(const std::string &context);
  static std::string normalizeCode(const std::string &code);
  static std::string normalizeWord(const std::string &word);
  static std::string makeKey(const std::string &ctx2,
                             const std::string &code,
                             const std::string &word);
  static float decayFactor(int64_t lastSec, int64_t nowSec);

  void applyDeltaLocked(const std::string &ctx2,
                        const std::string &code,
                        const std::string &word,
                        float addRegret,
                        float addBoost,
                        float decayBoostFactor,
                        bool clearRegret,
                        int64_t nowSec);
  void pruneLocked(int64_t nowSec);

  mutable std::mutex mutex_;
  std::string path_;
  std::unordered_map<std::string, RegretEntry> entries_;
  bool dirty_ = false;
  size_t pendingWrites_ = 0;
  int64_t lastFlushSec_ = 0;
};

}  // namespace zg

#endif  // ZG_CORE_CONTEXTUAL_REGRET_H_
