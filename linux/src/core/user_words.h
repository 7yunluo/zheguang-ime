// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 用户词库的置顶索引：当前编码命中的用户词提到候选最前。
#ifndef ZG_CORE_USER_WORDS_H_
#define ZG_CORE_USER_WORDS_H_

#include <cstdint>
#include <functional>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "core/types.h"

namespace zg {

/**
 * 用户词库（手动词、学习词、导入的用户词库）的置顶与整句参组索引。
 *
 * 按当前方案把每个词编成码：整码命中时直接置顶；多音节输入且非系统词典现成整词时，
 * 允许学到的常用单字（如口癖字「喵」）与用户词参与整句组合。
 */
class UserWords {
 public:
  static UserWords &instance();

  /** 读 `dir` 下的词库文本并建索引；目录文件变化时会自动重读。 */
  void load(const std::string &dir);

  /** 预建指定方案的码索引（启动预热时调用，避免首次按键同步建表）。 */
  void prepareIndex(const std::string &schemaId);

  /** 清空已加载的内容，供测试重新加载。 */
  void reset();

  /** 词库中是否已收录该词。 */
  bool contains(const std::string &word) const;

  /** 直接写入或更新一条用户词（供实时学习与测试使用；[manual] 为真表示手动/固定词条）。 */
  void upsert(const std::string &word, const std::string &pinyin, int count,
              bool persist = false, bool manual = true);

  /** 按选词结果学习单字或词条：非首选单字或已在词库中的单字会累加次数。 */
  bool learn(const std::string &word, const std::string &code,
             const std::string &schemaId, bool wasFirstSlot,
             bool persist = true);

  /** 按候选自带的拼音学习单字或词条，用于部分选字时已由 rime 给出拼写的情况。 */
  bool learnPinyin(const std::string &word, const std::string &pinyin,
                   bool wasFirstSlot, bool persist = true);

  /** 从内存索引中移除指定词面；persist 为真时一并清理磁盘用户词库文件里的同名条目。 */
  void remove(const std::string &word, bool persist = true);

  /** 候选栏个人排序使用的一条用户词，手动词继续强置顶，学习词/导入词走次选位个人排序。 */
  struct PriorityCandidate {
    std::string word;
    int count = 0;
    bool manual = false;
    int64_t recentAt = 0;
    double personalScore = 0.0;
    bool exactMatch = true;
  };

  /** 计算「对数词频 + 7 天半衰期受限余温」长期个人排序分（供排序与单测复用）。 */
  static double personalScoreOf(int count, int64_t lastUsedSec, int64_t nowSec);

  /** 查指定词在当前输入编码/方案下对应的规范全拼音节；查不到时返回空串。 */
  std::string pinyinFor(const std::string &word, const std::string &input,
                        const std::string &schemaId,
                        const std::set<std::string> &fuzzyIds = {});

  /** 当前编码命中的用户词，按永久累计次数从多到少；手动词与自动学习词一并返回。 */
  std::vector<PriorityCandidate> priorityEntriesFor(
      const std::string &input, const std::string &schemaId,
      const std::set<std::string> &fuzzyIds = {});

  /** 当前编码命中的用户词词面，按永久累计次数从多到少；开启模糊音时一并展开近音编码查桶。 */
  std::vector<std::string> priorityFor(const std::string &input,
                                       const std::string &schemaId,
                                       const std::set<std::string> &fuzzyIds = {});

  /** 历史上仅自动学过一次的整句。手动词和本次会话刚选过的词仍按用户选择优先。 */
  bool isOneOffSentence(const std::string &word, const std::string &reading) const;

  /** 仅按完整读音匹配，避免把导入词的权重当作本人实际使用次数。 */
  bool hasRepeatedSelection(const std::string &word, const std::string &reading) const;

  /**
   * 常用字词参与整句：当整串输入对应多音节组句（首选并非系统词典现成整词）时，
   * 用用户词与高频习得单字拼出整句候选，排在系统默认组句前面。
   */
  std::vector<std::string> sentenceWordsFor(
      const std::string &input, const std::string &schemaId,
      const std::set<std::string> &fuzzyIds, const Candidates &raw,
      const std::function<Candidates(const std::string &)> &probe);

 private:
  /** 一条用户词：词面、拼音音节、次数，以及出现顺序（同次数时保持原序）。 */
  struct Entry {
    std::string word;
    std::string pinyin;
    int count = 1;
    int order = 0;
    bool manual = false;
    // 导入词仍可按整码置顶。句内替换只采纳手动添加或有重复选词记录的词。
    bool composable = false;
  };

  void reloadIfChanged(bool force = false);
  void loadFromDir(const std::string &dir);

  /** 按方案重建码索引；方案换了才重建。 */
  void buildIndex(const std::string &schemaId);

  /** 向当前方案的码索引增量写入单条词（O(1)，避免每次学习重建整张索引）。 */
  void indexEntry(uint32_t slot, const std::string &schemaId);

  /** 不触发磁盘时间戳检查的内部查询，供 priorityEntriesFor 与整句组合内层复用。 */
  std::vector<PriorityCandidate> priorityEntriesForNoReload(
      const std::string &input, const std::string &schemaId,
      const std::set<std::string> &fuzzyIds, bool forComposition = false);

  /** 不触发磁盘时间戳检查的词面查询，供 priorityFor 与整句组合内层复用。 */
  std::vector<std::string> priorityForNoReload(
      const std::string &input, const std::string &schemaId,
      const std::set<std::string> &fuzzyIds, bool forComposition = false);

  /** 查单音节下次数最高的单字及其使用次数。 */
  std::pair<std::string, int> topSingleCharFor(
      const std::string &code, const std::string &schemaId,
      const std::set<std::string> &fuzzyIds);

  /** 写入一条学习词，并记下最近学习时间。 */
  bool recordLearning(const std::string &word, const std::string &pinyin,
                      bool wasFirstSlot, bool persist);

  /** 判断该词条是否参与候选栏的永久个人排序（自动学习单字保护系统首选，手动单字允许强置顶）。 */
  bool shouldApplyPersonalBoost(const Entry &entry) const;

  /** 是否存在同音或同当前方案编码的竞争用户词（用于首词防御计数）。 */
  bool hasCompetingEntry(const std::string &word,
                         const std::string &pinyin) const;

  std::vector<Entry> entries_;
  std::unordered_map<std::string, uint32_t> entryByKey_;
  std::unordered_map<std::string, uint32_t> wordRefCount_;
  std::unordered_map<std::string, std::vector<uint32_t>> index_;
  /** 本进程最近学习过的词与时间戳（单调毫秒），用于刚打过的字词立刻前移到第 2 位。 */
  std::unordered_map<std::string, int64_t> recentlyLearned_;
  /** 持久化在 learned_recent.tsv 中的最近使用时间（Unix 秒），跨重启保留多天余温。 */
  std::unordered_map<std::string, int64_t> lastUsedSec_;
  int64_t lastRecentAt_ = 0;
  std::string dir_;
  std::string stamp_;
  int64_t lastStampCheckMs_ = 0;
  std::string indexedSchema_;
  bool loaded_ = false;
  bool indexReady_ = false;
};

}  // namespace zg

#endif  // ZG_CORE_USER_WORDS_H_
