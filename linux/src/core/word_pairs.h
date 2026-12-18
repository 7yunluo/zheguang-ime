// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端静默推测（Silent Prediction）：不弹任何额外上屏后联想框，
// 在后台静默学习中文上屏二元/多字后缀词对并结合静态搭配表，在用户输入下一词编码时静默提权高概率续写候选。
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
  static constexpr size_t kMaxRecentChars = 16;

  static WordPairs &instance();

  /** 加载用户自学习词对文件与可选的随包静态搭配表（支持 .tsv / .tsv.gz）。 */
  void load(const std::string &userPairsPath,
            const std::string &assocWordPath = {},
            const std::string &assocCharPath = {});

  /** 清空全部内存状态（供单元测试重入使用）。 */
  void reset();

  /** 直接记录一条「前词 → 后词」共现（内部自动转简体；行满时衰减淘汰最低频项，绝不锁死新习惯）。 */
  bool record(const std::string &previous, const std::string &word);

  /**
   * 处理一次实际文本上屏：
   * - 纯汉字词（1–8 字）：按当前会话上文与上一词静默学习词对，并推进上文滑窗；
   * - 非纯汉字（标点、英文、数字等）：视为断句，自动清空活跃上文。
   */
  bool onCommittedText(const std::string &committedText);

  /** 焦点切换、重置或会话结束时清空当前活跃上文，避免跨窗口串上下文。 */
  void clearActiveContext();

  std::string activeRecentContext() const;
  std::string activeLastWord() const;

  /** 是否有尚未落盘的新学词对。 */
  bool hasPendingFlush() const;

  /** 将脏数据原子落盘；force 为假时按条数与时间间隔节流，保持打字热路径零磁盘阻塞。 */
  bool flush(bool force = true);

  /** 查询指定前缀已记录的总观测次数。 */
  int observations(const std::string &previous) const;

  /** 查询指定前缀下按频次降序排列的后继词列表。 */
  std::vector<std::pair<std::string, int>> candidatesWithCounts(
      const std::string &previous, size_t limit = 12) const;

  /** 融合个人级联词对（含会话热启动）与静态搭配表，计算给定上文下的候选续写支撑分（简体键）。 */
  std::unordered_map<std::string, double> evidenceFor(
      const std::string &recentContext,
      const std::string &lastWord,
      size_t limit = 16) const;

  /**
   * 组字期静默重排：不增删候选、不弹独立预测窗；
   * 1. 同读音（同拼写注释）候选组内按上文证据提权；
   * 2. 多音节输入（activeExpected >= 2）首段等长整词中，将具备显著上文续写证据的候选静默前移（不越过置顶用户词）。
   */
  Candidates silentReorder(Candidates items,
                           int activeExpected,
                           bool validFullPinyin,
                           const std::set<std::string> &pinnedWords,
                           const std::string &recentContext,
                           const std::string &lastWord) const;

 private:
  WordPairs() = default;

  void recordLocked(const std::string &simpFrom, const std::string &simpNext,
                    int64_t now);
  void evictSmallestPrefixLocked();
  void loadUserPairsLocked(const std::string &path);
  static void loadAssocTable(
      const std::string &path,
      std::unordered_map<std::string, std::vector<std::string>> *out);

  mutable std::mutex mutex_;
  std::string userPairsPath_;
  std::unordered_map<std::string, std::unordered_map<std::string, int>> counts_;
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
