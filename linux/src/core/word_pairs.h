// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 记录会话上文与用户词对，支持跨分句记忆、45 天半衰期衰减、中英双语转移与上屏后下一词预测。
#ifndef ZG_CORE_WORD_PAIRS_H_
#define ZG_CORE_WORD_PAIRS_H_

#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "core/types.h"

namespace zg {

class WordPairs {
 public:
  static constexpr size_t kMaxPrefixes = 12000;
  static constexpr size_t kMaxNext = 16;
  static constexpr size_t kMaxSuffix = 4;
  static constexpr size_t kMaxWordChars = 8;
  static constexpr size_t kMaxRecentChars = 64;
  static constexpr double kDecayHalfLifeDays = 45.0;

  static WordPairs &instance();

  /** 加载用户自学习词对文件与可选的随包静态搭配表（支持 .tsv / .tsv.gz，兼容 3 列与带时间戳 4 列）。 */
  void load(const std::string &userPairsPath,
            const std::string &assocWordPath = {},
            const std::string &assocCharPath = {});

  /** 清空全部内存状态（供单元测试重入使用）。 */
  void reset();

  /** 直接记录一条「前词 → 后词」共现（支持中文与安全英文/技术词；nowSec==0 使用当前系统时间）。 */
  bool record(const std::string &previous, const std::string &word,
              int64_t nowSec = 0);

  /**
   * 处理一次实际文本上屏：
   * - 纯汉字与安全英文技术词推进会话上文并学习中↔中、中↔英、英↔中词对；
   * - 句内停顿标点（，、,:：）：保留跨分句 activeRecent_，仅清空 activeLastWord_；
   * - 句末标点（。！？；\n.!?;）或其它分隔符：视为断句，清空活跃上文。
   */
  bool onCommittedText(const std::string &committedText, int64_t nowSec = 0);

  /** 焦点切换、重置或会话结束时清空当前活跃上文，避免跨窗口串上下文。 */
  void clearActiveContext();

  std::string activeRecentContext() const;
  std::string activeLastWord() const;

  /** 是否有尚未落盘的新学词对。 */
  bool hasPendingFlush() const;

  /** 将脏数据原子落盘；force 为假时按条数与时间间隔节流，保持打字热路径零磁盘阻塞。 */
  bool flush(bool force = true);

  /** 查询指定前缀已记录的衰减后观测次数。 */
  int observations(const std::string &previous, int64_t nowSec = 0) const;

  /** 查询指定前缀下按衰减频次降序排列的后继词列表。 */
  std::vector<std::pair<std::string, int>> candidatesWithCounts(
      const std::string &previous, size_t limit = 12,
      int64_t nowSec = 0) const;

  /** 融合个人级联词对（含 45 天半衰期衰减与会话热启动）与静态搭配表，计算给定上文下的候选续写支撑分（简体键）。 */
  std::unordered_map<std::string, double> evidenceFor(
      const std::string &recentContext,
      const std::string &lastWord,
      size_t limit = 16,
      int64_t nowSec = 0) const;

  /**
   * 上屏后下一词联想预测：融合个人衰减词对、会话热启动、静态搭配表与可选主题缓存，
   * 抑制高频单字虚词垄断，返回按置信度排序的下一词建议列表。
   */
  std::vector<std::string> predictNext(const std::string &context,
                                       size_t limit = 8,
                                       int64_t nowSec = 0) const;

 private:
  struct CountEntry {
    double count = 0.0;
    int64_t lastSec = 0;
  };

  WordPairs() = default;

  static int64_t resolveNowSec(int64_t nowSec);
  static double decayFactor(int64_t lastSec, int64_t nowSec);
  void recordLocked(const std::string &fromKey, const std::string &nextKey,
                    int64_t nowSteadyMs, int64_t nowWallSec);
  void evictSmallestPrefixLocked(int64_t nowWallSec);
  void loadUserPairsLocked(const std::string &path);
  static void loadAssocTable(
      const std::string &path,
      std::unordered_map<std::string, std::vector<std::string>> *out);

  mutable std::mutex mutex_;
  std::string userPairsPath_;
  std::unordered_map<std::string, std::unordered_map<std::string, CountEntry>>
      counts_;
  std::unordered_map<std::string, std::unordered_map<std::string, int64_t>>
      sessionRecent_;
  std::unordered_map<std::string, std::vector<std::string>> assocWord_;
  std::unordered_map<std::string, std::vector<std::string>> assocChar_;

  std::string activeRecent_;
  std::string activeLastWord_;
  bool loaded_ = false;
  bool dirty_ = false;
  size_t pendingWrites_ = 0;
  int64_t lastFlushMs_ = 0;
};

}  // namespace zg

#endif  // ZG_CORE_WORD_PAIRS_H_
