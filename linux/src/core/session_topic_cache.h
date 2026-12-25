// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 跨句主题缓存：IDF 加权记住本会话与编辑器/剪贴板里的专名与主题词，永不因标点或英文清空。
#ifndef ZG_CORE_SESSION_TOPIC_CACHE_H_
#define ZG_CORE_SESSION_TOPIC_CACHE_H_

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace zg {

struct TopicBoostConfig {
  size_t maxEntries = 200;
  double sentenceDecay = 0.85;
  int64_t halfLifeMs = 15LL * 60 * 1000;      // 15 分钟时间半衰期
  int64_t clipboardTtlMs = 5LL * 60 * 1000;   // 剪贴板实体 5 分钟强加权窗口
  float maxBoost = 2.8f;
};

class SessionTopicCache {
 public:
  explicit SessionTopicCache(TopicBoostConfig cfg = {});

  static SessionTopicCache &instance();

  void reset();

  /** 句末断句时对现有主题权重做温和衰减（默认 ×0.85），绝不清空。 */
  void onSentenceBoundary(int64_t nowMs = 0);

  /** 记录一次已上屏文本中的主题实体（汉字词与特征英文/技术词）。 */
  void recordCommitted(const std::string &text, int64_t nowMs = 0);

  /** 从编辑器前后文冷启动主题实体（私密输入严格跳过）。 */
  void seedFromEditor(const std::string &beforeText,
                      const std::string &afterText = {},
                      bool privateInput = false,
                      int64_t nowMs = 0);

  /** 从最近剪贴板文本提取专名/技术实体（5 分钟内生效；私密输入严格跳过）。 */
  void seedFromClipboard(const std::string &clipText,
                         bool privateInput = false,
                         int64_t nowMs = 0);

  /** 计算单个候选词的 IDF 加权主题增益（范围 [0, maxBoost]）。 */
  float boostFor(const std::string &word, int64_t nowMs = 0) const;

  /** 批量计算候选词列表的主题增益映射（仅包含 > 0 的词）。 */
  std::unordered_map<std::string, float> boostMap(
      const std::vector<std::string> &candidates,
      int64_t nowMs = 0) const;

  /** 按当前衰减权重返回最活跃的主题实体（可用于预测与语音热词）。 */
  std::vector<std::string> topEntities(size_t limit = 16,
                                       int64_t nowMs = 0) const;

  size_t size() const;

 private:
  struct Entry {
    double strength = 0.0;
    int64_t lastMs = 0;
    bool fromClipboard = false;
    bool isAscii = false;
    std::string display;
  };

  static int64_t resolveNowMs(int64_t nowMs);
  static double idfWeightOf(const std::string &key, bool isAscii);
  void ingestTextLocked(const std::string &text, double baseWeight,
                        bool fromClipboard, int64_t now);
  void addTokenLocked(const std::string &key, const std::string &display,
                      double weight, bool fromClipboard, bool isAscii,
                      int64_t now);
  void pruneLocked(int64_t now);
  double decayedStrengthLocked(const Entry &e, int64_t now) const;

  TopicBoostConfig cfg_;
  mutable std::mutex mutex_;
  std::unordered_map<std::string, Entry> entries_;
};

}  // namespace zg

#endif  // ZG_CORE_SESSION_TOPIC_CACHE_H_
