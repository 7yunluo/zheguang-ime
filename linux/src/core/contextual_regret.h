// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 一键纠偏记忆表：记录「退格重选」与「跳过首选」信号，持久化至 contextual_regret.tsv（21 天半衰期）。
#ifndef ZG_CORE_CONTEXTUAL_REGRET_H_
#define ZG_CORE_CONTEXTUAL_REGRET_H_

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_map>

namespace zg {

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

  ContextualRegret() = default;

  static ContextualRegret &instance();

  /** 绑定并加载 TSV（格式：ctx2\tcode\tword\tregret\tboost\tlastSec）。 */
  void load(const std::string &path);

  /** 将脏数据原子落盘；force 为假时按写入次数与时间间隔节流。 */
  bool flush(bool force = true);

  /** 清空内存状态与路径（单元测试隔离用）。 */
  void reset();

  /** 退格重选：用户刚删除错词 `wrong` 并对同一编码 `code` 改选了 `right`。 */
  void recordBackspaceReplace(const std::string &context,
                              const std::string &code,
                              const std::string &wrong,
                              const std::string &right,
                              int64_t nowSec = 0);

  /** 跳过首位：用户在编码 `code` 下跳过默认首位 `skippedTop1`，主动选了 `chosen`。 */
  void recordSkipTop1(const std::string &context,
                      const std::string &code,
                      const std::string &skippedTop1,
                      const std::string &chosen,
                      int64_t nowSec = 0);

  /** 正常主动选词：清除该词残留的后悔罚分，避免永久打压。 */
  void recordIntentionalPick(const std::string &context,
                             const std::string &code,
                             const std::string &word,
                             int64_t nowSec = 0);

  /** 查询净打分增量（负值压制、正值提权，范围 [-4.5, +4.5]）。 */
  float netDelta(const std::string &context,
                 const std::string &code,
                 const std::string &word,
                 int64_t nowSec = 0) const;

  size_t size() const;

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
                        bool clearOpposite,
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
